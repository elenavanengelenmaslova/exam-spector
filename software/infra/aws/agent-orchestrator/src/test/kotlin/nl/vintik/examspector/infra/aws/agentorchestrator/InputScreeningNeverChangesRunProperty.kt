package nl.vintik.examspector.infra.aws.agentorchestrator

import kotlinx.coroutines.runBlocking
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.Tag
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.ObservedCall
import nl.vintik.examspector.agent.application.decision.ObservedRun
import nl.vintik.examspector.agent.application.decision.ObservedToolBody
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.agent.application.decision.ToolPayload
import nl.vintik.examspector.agent.application.decision.ToolResult
import nl.vintik.examspector.agent.application.decision.VerdictOutcome
import nl.vintik.examspector.agent.application.port.AgentPort
import nl.vintik.examspector.agent.application.port.AgentRequest
import nl.vintik.examspector.agent.application.port.AgentRevalidateArguments
import nl.vintik.examspector.agent.application.port.AgentSession
import nl.vintik.examspector.agent.application.port.AgentTranscript
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.InspectionSnapshot
import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.application.port.ReferenceChunkPort
import nl.vintik.examspector.agent.application.port.RepairStorePort
import nl.vintik.examspector.agent.application.port.ScreenItem
import nl.vintik.examspector.agent.application.port.ScreenSignal
import nl.vintik.examspector.agent.application.port.ScreenSignalKind
import nl.vintik.examspector.agent.application.port.ScreeningMode
import nl.vintik.examspector.agent.application.port.ScreeningPort
import nl.vintik.examspector.agent.application.port.StopReason
import nl.vintik.examspector.agent.application.port.StoredInspection
import nl.vintik.examspector.agent.application.port.ToolCallRecord
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.InspectionReport
import nl.vintik.examspector.agent.domain.model.ProposedOption
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.QuestionChange
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.SecurityFinding
import nl.vintik.examspector.agent.domain.model.SecurityFindingKind
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.ExamContext
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Property 26: input screening never changes the run.
 *
 * For any input screening signals (PROMPT_ATTACK per item, unavailable per item, or a call failure), the Harness
 * request, the tool calls, the verdict and the proposal equal those of the run with screening OFF; only
 * `securityFindings` differ, one per flagged item (or one for the failure).
 *
 * **Validates: Requirements 18.2, 18.3, 18.6**
 */
@Tag("Property 26")
class InputScreeningNeverChangesRunProperty {
    private val id = InspectionId("0123456789abcdef0123456789abcdef0123456789abcdef")

    private val question = inspectionJson.decodeFromString<InspectionRequest>(
        """{"stem":"Which one?","format":"SINGLE_ANSWER",
           "options":[{"id":"a","text":"A","isCorrect":true},{"id":"b","text":"B","isCorrect":false}]}""",
    ).let { (InspectionRequestValidator.validate(it) as InspectionValidation.Valid).question }

    private val stored = StoredInspection(
        Inspection(id, question.copy(examContext = null), ExamContext(objective = "obj")),
        listOf(ChunkId("c-1"), ChunkId("c-2")),
    )

    private val labels = listOf(
        "question:stem", "question:option[0].text", "question:option[1].text", "context:objective", "chunk:0", "chunk:1",
    )

    /** One screening scenario: the signals the guardrail returns, or a failure of the call. */
    data class Scenario(val mode: ScreeningMode, val signals: List<ScreenSignal>, val failing: Boolean)

    @Provide
    fun scenarios(): Arbitrary<Scenario> {
        val signal = Combinators.combine(
            Arbitraries.of(ScreenSignalKind.PROMPT_ATTACK, ScreenSignalKind.SCREENING_UNAVAILABLE),
            Arbitraries.of(labels),
        ).`as` { kind, source -> ScreenSignal(kind, source) }
        return Combinators.combine(
            Arbitraries.of(ScreeningMode.DETECT, ScreeningMode.ENFORCE),
            signal.list().ofMaxSize(8),
            Arbitraries.of(true, false),
        ).`as` { mode, signals, failing -> Scenario(mode, signals, failing) }
    }

    private class Store(private val stored: StoredInspection) : RepairStorePort {
        var report: InspectionReport? = null
        var failed: FailureReason? = null
        override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) = error("not expected")
        override suspend fun snapshot(inspectionId: InspectionId): InspectionSnapshot? = null
        override suspend fun load(inspectionId: InspectionId) = stored
        override suspend fun markRunning(inspectionId: InspectionId) = Unit
        override suspend fun complete(inspectionId: InspectionId, outcome: VerdictOutcome) = Unit
        override suspend fun complete(inspectionId: InspectionId, report: InspectionReport) { this.report = report }
        override suspend fun fail(inspectionId: InspectionId, reason: FailureReason) { failed = reason }
    }

    private class Chunks : ReferenceChunkPort {
        override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) = Unit
        override suspend fun chunk(inspectionId: InspectionId, chunkId: ChunkId) =
            ReferenceChunk(chunkId, "chunk text ${chunkId.value}")
    }

    private class RecordingAgent(private val transcript: AgentTranscript) : AgentPort {
        val requests = mutableListOf<AgentRequest>()
        override suspend fun run(session: AgentSession, request: AgentRequest): AgentTranscript {
            requests += request
            return transcript
        }
    }

    private class FakeScreen(private val signals: List<ScreenSignal>, private val failing: Boolean) : ScreeningPort {
        override suspend fun screenInputs(items: List<ScreenItem>): List<ScreenSignal> {
            check(!failing) { "guardrail down" }
            return signals
        }
        override suspend fun screenOutputs(fields: List<ScreenItem>): List<ScreenSignal> = emptyList()
    }

    private fun proposed() = ProposedQuestion(
        "Better?",
        listOf(ProposedOption("a", "A", true, "x"), ProposedOption("b", "B", false, "y")),
        QuestionFormat.MULTIPLE_CHOICE,
    )

    private fun report(verdict: Verdict) = ReviewReport(
        listOf(Assessment(ReviewDimension.FACTUAL_CORRECTNESS, verdict, "x", evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE)),
    )

    private val reviewCall = ObservedCall(
        ToolResult.Succeeded(ToolName.REVIEW_QUESTION, ToolPayload.Opaque),
        ObservedToolBody.Review(QuestionDigest.of(question), ReviewOutcome.Reviewed(report(Verdict.FAIL))),
    )
    private val revalidateCall = ObservedCall(
        ToolResult.Succeeded(ToolName.REVALIDATE_CORRECTED_QUESTION, ToolPayload.Opaque),
        ObservedToolBody.Revalidation(
            proposed(),
            RevalidationResult(StructuralOutcome.Valid, report(Verdict.PASS), complete = true),
        ),
    )
    private val transcript = AgentTranscript(
        listOf(reviewCall, revalidateCall).map { ToolCallRecord(it.result.tool, it.result) },
        StopReason.END_TURN,
        observedRun = ObservedRun(listOf(reviewCall, revalidateCall)),
        revalidateArguments = listOf(AgentRevalidateArguments(changes = listOf(QuestionChange("stem", "reworded", "why")))),
    )

    private data class RunResult(val store: Store, val agent: RecordingAgent)

    private fun execute(mode: ScreeningMode, screen: ScreeningPort): RunResult {
        val store = Store(stored)
        val agent = RecordingAgent(transcript)
        val runner = InspectionRunner(
            store,
            agent,
            AgentRequestBuilder(HarnessConfig("arn:harness", "ep", 5, 100, 60)),
            SessionIdGenerator(),
            RepairBudgetConfig(),
            Chunks(),
            mode,
            { screen },
        ) { true }
        runBlocking { runner.run(id) }
        return RunResult(store, agent)
    }

    @Property(tries = 100)
    fun `input screening signals never change the harness request, tool calls, verdict or proposal`(
        @ForAll("scenarios") scenario: Scenario,
    ) {
        val baseline = execute(ScreeningMode.OFF, FakeScreen(emptyList(), failing = false))
        val screened = execute(scenario.mode, FakeScreen(scenario.signals, scenario.failing))

        assertNull(screened.store.failed)
        assertEquals(baseline.agent.requests, screened.agent.requests)

        val base = baseline.store.report!!
        val actual = screened.store.report!!
        assertEquals(base.verdict, actual.verdict)
        assertEquals(base.attempts, actual.attempts)
        assertEquals(base.changes, actual.changes)
        assertEquals(base.unresolvedFindings, actual.unresolvedFindings)
        assertEquals(base.proposal?.copy(proposalId = actual.proposal!!.proposalId), actual.proposal)

        val expected: List<SecurityFinding> = if (scenario.failing) {
            listOf(SecurityFinding(SecurityFindingKind.SCREENING_UNAVAILABLE, "input"))
        } else {
            scenario.signals.map {
                SecurityFinding(
                    if (it.kind == ScreenSignalKind.SCREENING_UNAVAILABLE) SecurityFindingKind.SCREENING_UNAVAILABLE
                    else SecurityFindingKind.PROMPT_ATTACK_DETECTED,
                    it.source,
                )
            }.distinct()
        }
        assertEquals(expected.toSet(), actual.securityFindings.toSet())
        assertEquals(expected.size, actual.securityFindings.size)
        assertEquals(emptyList(), base.securityFindings)
    }
}
