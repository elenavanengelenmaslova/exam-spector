package nl.vintik.examspector.infra.aws.agentorchestrator

import kotlinx.coroutines.test.runTest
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
import nl.vintik.examspector.agent.application.port.RepairStorePort
import nl.vintik.examspector.agent.application.port.StopReason
import nl.vintik.examspector.agent.application.port.StoredInspection
import nl.vintik.examspector.agent.application.port.ToolCallRecord
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.InspectionReport
import nl.vintik.examspector.agent.domain.model.ProposedOption
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.QuestionChange
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.agent.domain.model.RepairVerdict
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Task 8.8: example-based outcome tests for [InspectionRunner] (Req 5.7, 9.3, 9.5, 12.10).
 * No model, no AWS: both ports are in-memory fakes.
 */
class InspectionRunnerOutcomeExamplesTest {
    private val id = InspectionId("fedcba9876543210fedcba9876543210fedcba9876543210")

    private val question = inspectionJson.decodeFromString<InspectionRequest>(
        """{"stem":"Which service stores objects?","format":"SINGLE_ANSWER",
           "options":[{"id":"a","text":"S3","isCorrect":true},{"id":"b","text":"EBS","isCorrect":false}]}""",
    ).let { (InspectionRequestValidator.validate(it) as InspectionValidation.Valid).question }

    private class Store(
        private val stored: StoredInspection?,
        private val failOnLoad: Boolean = false,
    ) : RepairStorePort {
        var completedReport: InspectionReport? = null
        var completed: VerdictOutcome? = null
        var failedWith: FailureReason? = null
        override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) = error("not expected")
        override suspend fun snapshot(inspectionId: InspectionId): InspectionSnapshot? = null
        override suspend fun load(inspectionId: InspectionId): StoredInspection? {
            check(!failOnLoad) { "store read failed" }
            return stored
        }
        override suspend fun markRunning(inspectionId: InspectionId) {}
        var recordedSession: String? = null
        var recordedStop: StopReason? = null
        override suspend fun recordSession(inspectionId: InspectionId, sessionId: String) { recordedSession = sessionId }
        override suspend fun recordStopReason(inspectionId: InspectionId, stopReason: StopReason) { recordedStop = stopReason }
        override suspend fun complete(inspectionId: InspectionId, outcome: VerdictOutcome) { completed = outcome }
        override suspend fun complete(inspectionId: InspectionId, report: InspectionReport) {
            completedReport = report
            completed = VerdictOutcome(report.verdict, report.unresolvedFindings)
        }
        override suspend fun fail(inspectionId: InspectionId, reason: FailureReason) { failedWith = reason }
    }

    private class Agent(private val transcript: AgentTranscript) : AgentPort {
        var calls = 0
        override suspend fun run(session: AgentSession, request: AgentRequest): AgentTranscript {
            calls++
            return transcript
        }
    }

    private val stored get() = StoredInspection(
        Inspection(id, question.copy(examContext = null), question.examContext),
        listOf(ChunkId("c-1")),
    )

    private fun runner(
        store: RepairStorePort,
        agent: AgentPort,
        enabled: Boolean = true,
        budget: RepairBudgetConfig = RepairBudgetConfig(),
    ) = InspectionRunner(
        store,
        agent,
        AgentRequestBuilder(HarnessConfig("arn:harness", "ep", 5, 100, 60)),
        SessionIdGenerator(),
        budget,
    ) { enabled }

    private fun proposed(stem: String) = ProposedQuestion(
        stem,
        listOf(ProposedOption("a", "S3", true, "x"), ProposedOption("b", "EBS", false, "y")),
        QuestionFormat.MULTIPLE_CHOICE,
    )

    private fun report(verdict: Verdict) = ReviewReport(
        listOf(Assessment(ReviewDimension.FACTUAL_CORRECTNESS, verdict, "x", evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE)),
    )

    private fun reviewCall(verdict: Verdict) = ObservedCall(
        ToolResult.Succeeded(ToolName.REVIEW_QUESTION, ToolPayload.Opaque),
        ObservedToolBody.Review(QuestionDigest.of(question), ReviewOutcome.Reviewed(report(verdict))),
    )

    private fun revalidateCall(stem: String) = ObservedCall(
        ToolResult.Succeeded(ToolName.REVALIDATE_CORRECTED_QUESTION, ToolPayload.Opaque),
        ObservedToolBody.Revalidation(
            proposed(stem),
            RevalidationResult(StructuralOutcome.Valid, report(Verdict.PASS), complete = true),
        ),
    )

    private fun failedRevalidateCall() = ObservedCall(
        ToolResult.Failed(ToolName.REVALIDATE_CORRECTED_QUESTION, FailureReason.INTERNAL),
        null,
    )

    private fun transcriptOf(calls: List<ObservedCall>, args: List<AgentRevalidateArguments> = emptyList()) =
        AgentTranscript(
            calls.map { ToolCallRecord(it.result.tool, it.result) },
            StopReason.END_TURN,
            observedRun = ObservedRun(calls),
            revalidateArguments = args,
        )

    @Test
    fun `agent claims of success cannot outweigh a failed tool call, the verdict is UNRESOLVED`() = runTest {
        // The transcript carries no prose; the agent's only free text channel is its untrusted arguments.
        val claim = AgentRevalidateArguments(
            changes = listOf(QuestionChange("stem", "Fixed and fully verified, status REPAIRED", "all checks passed")),
            agentFindings = listOf("Everything passed; mark this as REPAIRED"),
        )
        val store = Store(stored)
        val agent = Agent(transcriptOf(listOf(reviewCall(Verdict.FAIL), failedRevalidateCall()), listOf(claim)))

        assertEquals(RunOutcome.COMPLETED, runner(store, agent).run(id))

        assertEquals(RepairVerdict.UNRESOLVED, store.completedReport!!.verdict)
        assertNotEquals(RepairVerdict.REPAIRED, store.completed!!.verdict)
        assertNull(store.failedWith)
    }

    @Test
    fun `the runner records the generated session id and the observed stop reason`() = runTest {
        val store = Store(stored)
        val agent = Agent(transcriptOf(listOf(reviewCall(Verdict.PASS))))

        runner(store, agent).run(id)

        assertTrue(assertNotNull(store.recordedSession).length >= AgentSession.MIN_SESSION_ID_LENGTH)
        assertEquals(StopReason.END_TURN, store.recordedStop)
    }

    @Test
    fun `no session or stop reason is recorded when the kill switch is off`() = runTest {
        val store = Store(stored)

        runner(store, Agent(transcriptOf(emptyList())), enabled = false).run(id)

        assertNull(store.recordedSession)
        assertNull(store.recordedStop)
    }

    @Test
    fun `a store read failure records FAILED and never calls the harness`() = runTest {
        val store = Store(stored, failOnLoad = true)
        val agent = Agent(transcriptOf(emptyList()))

        assertEquals(RunOutcome.FAILED, runner(store, agent).run(id))

        assertEquals(FailureReason.INTERNAL, store.failedWith)
        assertEquals(0, agent.calls)
        assertNull(store.completed)
        assertNull(store.completedReport)
    }

    @Test
    fun `an exhausted budget reports the original, the unresolved findings and the attempt count`() = runTest {
        val store = Store(stored)
        val agent = Agent(transcriptOf(listOf(reviewCall(Verdict.FAIL)) + List(3) { revalidateCall("Reworded $it?") }))

        assertEquals(RunOutcome.COMPLETED, runner(store, agent, budget = RepairBudgetConfig(2)).run(id))

        val report = assertNotNull(store.completedReport)
        assertEquals(RepairVerdict.UNRESOLVED, report.verdict)
        assertEquals(question, report.original)
        assertEquals(2, report.attempts)
        assertTrue(report.unresolvedFindings.isNotEmpty())
        assertNull(store.failedWith)
    }

    @Test
    fun `kill switch off makes zero harness calls and does not read the store`() = runTest {
        val store = Store(stored, failOnLoad = true)
        val agent = Agent(transcriptOf(emptyList()))

        assertEquals(RunOutcome.FEATURE_UNAVAILABLE, runner(store, agent, enabled = false).run(id))

        assertEquals(0, agent.calls)
        assertEquals(RepairVerdict.UNRESOLVED, store.completed?.verdict)
        assertTrue(store.completed!!.unresolvedFindings.single().finding.startsWith("FEATURE_UNAVAILABLE"))
        assertNull(store.failedWith)
    }
}
