package nl.vintik.examspector.infra.aws.agentorchestrator

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.ObservedToolBody
import nl.vintik.examspector.agent.application.decision.ReportAssembler
import nl.vintik.examspector.agent.application.decision.ReviewScope
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.agent.application.decision.VerdictOutcome
import nl.vintik.examspector.agent.application.port.AgentPort
import nl.vintik.examspector.agent.application.port.AgentRevalidateArguments
import nl.vintik.examspector.agent.application.port.AgentTranscript
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.application.port.ReferenceChunkPort
import nl.vintik.examspector.agent.application.port.RepairStorePort
import nl.vintik.examspector.agent.application.port.StoredInspection
import nl.vintik.examspector.agent.application.port.ScreenItem
import nl.vintik.examspector.agent.application.port.ScreenSignal
import nl.vintik.examspector.agent.application.port.ScreeningMode
import nl.vintik.examspector.agent.application.port.ScreeningPort
import nl.vintik.examspector.agent.domain.model.SecurityFinding
import nl.vintik.examspector.agent.domain.model.SecurityFindingKind
import nl.vintik.examspector.agent.domain.model.Finding
import nl.vintik.examspector.agent.domain.model.ProposalId
import nl.vintik.examspector.agent.domain.model.RepairVerdict

private val logger = KotlinLogging.logger {}

/** Default screening port: reports nothing. Never used when the mode is `OFF`. */
private object NoScreening : ScreeningPort {
    override suspend fun screenInputs(items: List<ScreenItem>): List<ScreenSignal> = emptyList()
    override suspend fun screenOutputs(fields: List<ScreenItem>): List<ScreenSignal> = emptyList()
}

/** What one runner invocation did to the inspection. Content-free; used for logging and tests. */
internal enum class RunOutcome { FEATURE_UNAVAILABLE, COMPLETED, FAILED, NOT_FOUND }

/**
 * Runs one inspection end to end (Req 5.2, 9.10, 10.6-10.9). Pure orchestration over ports; all AWS wiring
 * lives in the adapters.
 *
 * Order, normative:
 * 1. [aiReviewEnabled] (the inherited `KillSwitchGate`) is checked **first**. Disabled completes the
 *    inspection as feature-unavailable (`UNRESOLVED` plus one clearly marked finding) with **zero** agent
 *    calls (Req 10.6).
 * 2. mark `RUNNING`, load the stored inspection, generate fresh sessions, build the request from stored
 *    data and the server-owned [HarnessConfig] only.
 * 3. run the agent and receive an observed transcript.
 * 4. a transcript with a failure (error event or limit stop reason) fails the inspection: it is never
 *    completed, so it can never be `REPAIRED` (Req 10.8). ExamSpector is suggest-only: there is no
 *    approval hand-off and no `AWAITING_APPROVAL` state.
 * 5. otherwise [ReportAssembler] builds the full report from the **observed run only** (typed tool-result
 *    bodies, never the agent's closing prose); the verdict is computed there by `FinalVerdictPolicy`.
 *    The agent's untrusted arguments come from the revalidation call that was the last one admitted
 *    within the [budget], matched by ordinal. The Runner generates the [ProposalId].
 *    The full report is stored with `RepairStorePort.complete(id, report)`.
 *    Screening (Req 18.3, 18.9, 18.11): when [screeningMode] is not `OFF`, inputs (question parts, exam
 *    context, each chunk separately) are screened before the harness is invoked and the assembled report's
 *    free text after assembly. Screening is built per inspection, runs only after the kill switch, appends
 *    content-free Security_Findings and never alters the verdict; in `ENFORCE` it only replaces flagged
 *    output text. A screening failure is a `SCREENING_UNAVAILABLE` finding, never a failed run.
 * 6. any exception fails the inspection with the fixed reason `INTERNAL`; the run is never retried
 *    (Req 9.10), and only the exception type is logged.
 */
internal class InspectionRunner(
    private val store: RepairStorePort,
    private val agent: AgentPort,
    private val requests: AgentRequestBuilder,
    private val sessions: SessionIdGenerator,
    private val budget: RepairBudgetConfig = RepairBudgetConfig(),
    private val chunkReader: ReferenceChunkPort? = null,
    private val screeningMode: ScreeningMode = ScreeningMode.OFF,
    private val screeningFactory: (InspectionId) -> ScreeningPort = { NoScreening },
    private val aiReviewEnabled: () -> Boolean,
) {
    suspend fun run(id: InspectionId): RunOutcome =
        try {
            execute(id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            logger.error { "Inspection run failed inspectionId=${id.value} exceptionType=${error.javaClass.name}" }
            recordFailure(id, FailureReason.INTERNAL)
            RunOutcome.FAILED
        }

    private suspend fun execute(id: InspectionId): RunOutcome {
        if (!aiReviewEnabled()) {
            store.complete(id, FEATURE_UNAVAILABLE)
            logger.info { "Inspection completed as feature-unavailable inspectionId=${id.value} harnessCalls=0" }
            return RunOutcome.FEATURE_UNAVAILABLE
        }
        val stored = store.load(id)
        if (stored == null) {
            logger.warn { "Inspection not found inspectionId=${id.value}" }
            return RunOutcome.NOT_FOUND
        }
        store.markRunning(id)
        val screening = if (screeningMode == ScreeningMode.OFF) null else RunScreening(screeningMode, screeningFactory(id))
        val inputFindings = screening?.let { screenInputs(it, id, stored) }.orEmpty()
        val session = sessions.generate(id)
        store.recordSession(id, session.runtimeSessionId)
        val request = requests.build(stored.inspection, stored.chunkIds)
        val transcript = agent.run(session, request)
        store.recordStopReason(id, transcript.stopReason)
        logger.info {
            "Harness run observed inspectionId=${id.value} toolCalls=${transcript.toolCalls.size} " +
                "stopReason=${transcript.stopReason.name} failure=${transcript.failure?.name ?: "none"}"
        }
        transcript.failure?.let {
            store.fail(id, it)
            return RunOutcome.FAILED
        }
        val original = stored.inspection.question.copy(examContext = stored.inspection.examContext)
        val arguments = lastAdmittedArguments(transcript)
        val report = ReportAssembler.assemble(
            ReportAssembler.Input(
                original = original,
                run = transcript.observedRun,
                maxAttempts = budget.maxAttempts,
                proposalId = ProposalId.generate(),
                scope = ReviewScope(stored.chunkIds.toSet()),
                agentChanges = arguments.changes,
                agentCitations = arguments.citations,
                agentFindings = arguments.agentFindings,
                proposedExamContext = arguments.proposedExamContext,
            ),
        )
        val screened = screening?.screenOutputs(report, inputFindings) ?: report
        store.complete(id, screened)
        logger.info {
            "Inspection completed inspectionId=${id.value} verdict=${report.verdict.name} attempts=${report.attempts}"
        }
        return RunOutcome.COMPLETED
    }

    /** Reads each chunk by id for screening; a failed read is a content-free finding and never fails the run. */
    private suspend fun screenInputs(screening: RunScreening, id: InspectionId, stored: StoredInspection): List<SecurityFinding> {
        val read = mutableListOf<ReferenceChunk>()
        var unreadable = false
        for (chunkId in stored.chunkIds) {
            try {
                chunkReader?.chunk(id, chunkId)?.let { read += it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                logger.warn { "Chunk read for screening failed inspectionId=${id.value} exceptionType=${error.javaClass.name}" }
                unreadable = true
            }
        }
        val findings = screening.screenInputs(stored.inspection.question, stored.inspection.examContext, read)
        return if (unreadable) {
            (findings + SecurityFinding(SecurityFindingKind.SCREENING_UNAVAILABLE, "chunks")).distinct()
        } else {
            findings
        }
    }

    /**
     * The agent's arguments of the last admitted revalidation that produced a body, matched by ordinal
     * (the n-th revalidate call has the n-th arguments entry). Calls past the budget are never admitted.
     */
    private fun lastAdmittedArguments(transcript: AgentTranscript): AgentRevalidateArguments {
        val admitted = transcript.observedRun.calls
            .filter { it.result.tool == ToolName.REVALIDATE_CORRECTED_QUESTION }
            .take(budget.maxAttempts)
        val ordinal = admitted.indexOfLast { it.body is ObservedToolBody.Revalidation }
        return transcript.revalidateArguments.getOrNull(ordinal) ?: AgentRevalidateArguments()
    }

    /** Best effort: a failure to record the failure is logged and swallowed; the run is never retried. */
    private suspend fun recordFailure(id: InspectionId, reason: FailureReason) {
        try {
            store.fail(id, reason)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            logger.error { "Could not record failure inspectionId=${id.value} exceptionType=${error.javaClass.name}" }
        }
    }

    companion object {
        /** Fixed, clearly marked result when AI review is switched off. Never carries content. */
        val FEATURE_UNAVAILABLE = VerdictOutcome(
            RepairVerdict.UNRESOLVED,
            listOf(
                Finding(
                    dimension = null,
                    finding = "FEATURE_UNAVAILABLE: AI review is disabled; no inspection was performed.",
                    resolved = false,
                    reason = "The AI_REVIEW_ENABLED kill switch is off.",
                ),
            ),
        )
    }
}
