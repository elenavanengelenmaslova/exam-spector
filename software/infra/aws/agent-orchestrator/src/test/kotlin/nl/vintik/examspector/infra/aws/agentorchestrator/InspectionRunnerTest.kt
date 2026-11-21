package nl.vintik.examspector.infra.aws.agentorchestrator

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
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
import nl.vintik.examspector.agent.application.port.AgentRevalidateArguments
import nl.vintik.examspector.agent.application.port.AgentRequest
import nl.vintik.examspector.agent.application.port.AgentSession
import nl.vintik.examspector.agent.application.port.AgentTranscript
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.InspectionSnapshot
import nl.vintik.examspector.agent.application.port.InspectionStatus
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
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict
import nl.vintik.examspector.agent.domain.model.RepairVerdict
import org.slf4j.LoggerFactory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InspectionRunnerTest {
    private val id = InspectionId("0123456789abcdef0123456789abcdef0123456789abcdef")
    private val secret = "SECRET-STEM-TEXT-9d1"

    private val question = inspectionJson.decodeFromString<InspectionRequest>(
        """{"stem":"$secret","format":"SINGLE_ANSWER",
           "options":[{"id":"a","text":"A","isCorrect":true},{"id":"b","text":"B","isCorrect":false}]}""",
    ).let { (InspectionRequestValidator.validate(it) as InspectionValidation.Valid).question }

    private class FakeStore(private val stored: StoredInspection?, private val failOnComplete: Boolean = false) :
        RepairStorePort {
        override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) = error("not expected")
        val events = mutableListOf<String>()
        var completed: VerdictOutcome? = null
        var completedReport: InspectionReport? = null
        var failedWith: FailureReason? = null
        override suspend fun snapshot(inspectionId: InspectionId): InspectionSnapshot? = null
        override suspend fun load(inspectionId: InspectionId) = stored.also { events += "load" }
        override suspend fun markRunning(inspectionId: InspectionId) { events += "running" }
        override suspend fun complete(inspectionId: InspectionId, outcome: VerdictOutcome) {
            events += "complete"
            check(!failOnComplete) { "store down" }
            completed = outcome
        }
        override suspend fun complete(inspectionId: InspectionId, report: InspectionReport) {
            events += "complete"
            check(!failOnComplete) { "store down" }
            completedReport = report
            completed = VerdictOutcome(report.verdict, report.unresolvedFindings)
        }
        override suspend fun fail(inspectionId: InspectionId, reason: FailureReason) {
            events += "fail"
            failedWith = reason
        }
    }

    private class FakeAgent(private val transcript: () -> AgentTranscript) : AgentPort {
        var calls = 0
        var lastSession: AgentSession? = null
        var lastRequest: AgentRequest? = null
        override suspend fun run(session: AgentSession, request: AgentRequest): AgentTranscript {
            calls++
            lastSession = session
            lastRequest = request
            return transcript()
        }
    }

    private val stored get() = StoredInspection(
        Inspection(id, question.copy(examContext = null), question.examContext),
        listOf(ChunkId("c-1")),
    )

    private val appender = ListAppender<ILoggingEvent>()
    private val rootLogger = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger

    @BeforeTest
    fun attach() {
        appender.start()
        rootLogger.addAppender(appender)
    }

    @AfterTest
    fun detach() {
        rootLogger.detachAppender(appender)
    }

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

    private fun ok(tool: ToolName) = ToolCallRecord(tool, ToolResult.Succeeded(tool, ToolPayload.Opaque))

    @Test
    fun `kill switch off completes as feature unavailable with zero harness calls and no load`() = runTest {
        val store = FakeStore(stored)
        val agent = FakeAgent { error("must not be called") }

        val outcome = runner(store, agent, enabled = false).run(id)

        assertEquals(RunOutcome.FEATURE_UNAVAILABLE, outcome)
        assertEquals(0, agent.calls)
        assertEquals(listOf("complete"), store.events)
        assertEquals(RepairVerdict.UNRESOLVED, store.completed?.verdict)
        assertTrue(store.completed!!.unresolvedFindings.single().finding.startsWith("FEATURE_UNAVAILABLE"))
    }

    @Test
    fun `successful run marks running then completes with a policy-computed verdict, never REPAIRED without a review`() = runTest {
        val store = FakeStore(stored)
        val agent = FakeAgent { AgentTranscript(listOf(ok(ToolName.REVIEW_QUESTION)), StopReason.END_TURN) }

        val outcome = runner(store, agent).run(id)

        assertEquals(RunOutcome.COMPLETED, outcome)
        assertEquals(listOf("load", "running", "complete"), store.events)
        assertEquals(1, agent.calls)
        assertEquals(RepairVerdict.UNRESOLVED, store.completed?.verdict)
        assertEquals(listOf(ChunkId("c-1")), agent.lastRequest?.chunkIds)
        assertTrue(agent.lastSession!!.runtimeSessionId.length >= AgentSession.MIN_SESSION_ID_LENGTH)
    }

    @Test
    fun `a failed tool call never yields REPAIRED`() = runTest {
        val failed = ToolCallRecord(
            ToolName.REVALIDATE_CORRECTED_QUESTION,
            ToolResult.Failed(ToolName.REVALIDATE_CORRECTED_QUESTION, FailureReason.INTERNAL),
        )
        val store = FakeStore(stored)
        val agent = FakeAgent { AgentTranscript(listOf(ok(ToolName.REVIEW_QUESTION), failed), StopReason.END_TURN) }

        runner(store, agent).run(id)

        assertNotEquals(RepairVerdict.REPAIRED, store.completed?.verdict)
        assertEquals(RepairVerdict.UNRESOLVED, store.completed?.verdict)
    }

    @Test
    fun `limit stop reasons and stream errors fail the inspection and are never completed`() = runTest {
        listOf(StopReason.MAX_ITERATIONS, StopReason.MAX_TOKENS, StopReason.TIMEOUT, StopReason.ERROR).forEach { stop ->
            val store = FakeStore(stored)
            val agent = FakeAgent { AgentTranscript(emptyList(), stop, FailureReason.INTERNAL) }

            val outcome = runner(store, agent).run(id)

            assertEquals(RunOutcome.FAILED, outcome, "$stop")
            assertEquals(FailureReason.INTERNAL, store.failedWith, "$stop")
            assertNull(store.completed, "$stop")
        }
    }

    @Test
    fun `an exception from the agent fails the inspection with the fixed reason and is not retried`() = runTest {
        val store = FakeStore(stored)
        val agent = FakeAgent { throw IllegalStateException("boom $secret") }

        val outcome = runner(store, agent).run(id)

        assertEquals(RunOutcome.FAILED, outcome)
        assertEquals(FailureReason.INTERNAL, store.failedWith)
        assertEquals(1, agent.calls)
        assertNull(store.completed)
    }

    @Test
    fun `an exception while completing fails the inspection`() = runTest {
        val store = FakeStore(stored, failOnComplete = true)
        val agent = FakeAgent { AgentTranscript(emptyList(), StopReason.END_TURN) }

        assertEquals(RunOutcome.FAILED, runner(store, agent).run(id))
        assertEquals(FailureReason.INTERNAL, store.failedWith)
    }

    @Test
    fun `a missing inspection touches nothing and calls no harness`() = runTest {
        val store = FakeStore(null)
        val agent = FakeAgent { error("must not be called") }

        assertEquals(RunOutcome.NOT_FOUND, runner(store, agent).run(id))
        assertEquals(0, agent.calls)
        assertEquals(listOf("load"), store.events)
    }

    @Test
    fun `logs carry no question content even when the agent throws`() = runTest {
        val store = FakeStore(stored)
        runner(store, FakeAgent { throw IllegalStateException("boom $secret") }).run(id)
        runner(FakeStore(stored), FakeAgent { AgentTranscript(emptyList(), StopReason.END_TURN) }).run(id)

        assertTrue(appender.list.isNotEmpty())
        assertFalse(appender.list.any { secret in it.formattedMessage || it.throwableProxy != null })
    }

    private val original get() = question
    private fun proposed(stem: String) = ProposedQuestion(
        stem,
        listOf(ProposedOption("a", "A", true, "x"), ProposedOption("b", "B", false, "y")),
        QuestionFormat.MULTIPLE_CHOICE,
    )
    private fun report(verdict: Verdict) =
        ReviewReport(listOf(Assessment(ReviewDimension.FACTUAL_CORRECTNESS, verdict, "x", evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE)))
    private fun reviewCall(verdict: Verdict) = ObservedCall(
        ToolResult.Succeeded(ToolName.REVIEW_QUESTION, ToolPayload.Opaque),
        ObservedToolBody.Review(QuestionDigest.of(original), ReviewOutcome.Reviewed(report(verdict))),
    )
    private fun revalidateCall(stem: String) = ObservedCall(
        ToolResult.Succeeded(ToolName.REVALIDATE_CORRECTED_QUESTION, ToolPayload.Opaque),
        ObservedToolBody.Revalidation(
            proposed(stem),
            RevalidationResult(StructuralOutcome.Valid, report(Verdict.PASS), complete = true),
        ),
    )
    private fun transcriptOf(calls: List<ObservedCall>, args: List<AgentRevalidateArguments> = emptyList()) =
        AgentTranscript(
            calls.map { ToolCallRecord(it.result.tool, it.result) },
            StopReason.END_TURN,
            observedRun = ObservedRun(calls),
            revalidateArguments = args,
        )
    private fun changes(what: String) = AgentRevalidateArguments(changes = listOf(QuestionChange("stem", what, "why")))

    @Test
    fun `the full assembled report is stored with the unchanged original and a runner-generated proposal id`() = runTest {
        val store = FakeStore(stored)
        val agent = FakeAgent {
            transcriptOf(listOf(reviewCall(Verdict.FAIL), revalidateCall("Better?")), listOf(changes("reworded")))
        }

        assertEquals(RunOutcome.COMPLETED, runner(store, agent).run(id))

        val report = store.completedReport!!
        assertEquals(RepairVerdict.REPAIRED, report.verdict)
        assertEquals(original, report.original)
        assertEquals(1, report.attempts)
        assertEquals("reworded", report.changes.single().what)
        assertTrue(report.proposal!!.proposalId.value.isNotBlank())
    }

    @Test
    fun `the arguments of the last admitted revalidation are used by ordinal and calls past the budget are ignored`() = runTest {
        val store = FakeStore(stored)
        val agent = FakeAgent {
            transcriptOf(
                listOf(
                    reviewCall(Verdict.FAIL),
                    revalidateCall("First?"),
                    revalidateCall("Second?"),
                    revalidateCall("Third?"),
                ),
                listOf(changes("one"), changes("two"), changes("three")),
            )
        }

        runner(store, agent, budget = RepairBudgetConfig(2)).run(id)

        val report = store.completedReport!!
        assertEquals(2, report.attempts)
        assertEquals("Second?", report.proposal!!.question.stem)
        assertEquals("two", report.changes.single().what)
        assertNotEquals(RepairVerdict.REPAIRED, report.verdict)
    }

    @Test
    fun `a run that exhausted the budget is unresolved, completed and never failed`() = runTest {
        val store = FakeStore(stored)
        val agent = FakeAgent {
            transcriptOf(listOf(reviewCall(Verdict.FAIL)) + List(3) { revalidateCall("S$it?") })
        }

        assertEquals(RunOutcome.COMPLETED, runner(store, agent, budget = RepairBudgetConfig(1)).run(id))
        assertEquals(RepairVerdict.UNRESOLVED, store.completedReport!!.verdict)
        assertNull(store.failedWith)
    }

    @Test
    fun `a run without a review is unresolved and a stream failure carries no verdict`() = runTest {
        val store = FakeStore(stored)
        runner(store, FakeAgent { transcriptOf(emptyList()) }).run(id)
        assertEquals(RepairVerdict.UNRESOLVED, store.completedReport!!.verdict)

        val failing = FakeStore(stored)
        runner(failing, FakeAgent { AgentTranscript(emptyList(), StopReason.ERROR, FailureReason.INTERNAL) }).run(id)
        assertNull(failing.completedReport)
        assertNull(failing.completed)
    }
}
