package nl.vintik.examspector.eval.harness

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import nl.vintik.examspector.eval.testScenario
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SubmitAndCollectTest {
    private val submission = Submission("run-1", testScenario("SCN-1"), 1)
    private val span = JsonPrimitive("span")
    private val spec = EvaluatorSpec("Builtin.GoalSuccessRate", EvaluationLevel.SESSION)

    private class FakeClient(
        private val statuses: List<InspectionSnapshot>,
        private val failSubmit: Boolean = false,
    ) : InspectionClientPort {
        var polls = 0
        var submits = 0
        override suspend fun submit(submission: Submission): InspectionHandle {
            submits++
            if (failSubmit) error("boom")
            return InspectionHandle("insp-1")
        }
        override suspend fun status(handle: InspectionHandle) = statuses[minOf(polls++, statuses.lastIndex)]
    }

    private class FakeSpans(private val responses: List<List<kotlinx.serialization.json.JsonElement>>) : SpanCollectorPort {
        var calls = 0
        override suspend fun spans(sessionId: String) = responses[minOf(calls++, responses.lastIndex)]
    }

    private class FakeEval(private val fail: Boolean = false) : EvaluationPort {
        val requests = mutableListOf<EvaluationRequest>()
        override suspend fun evaluate(request: EvaluationRequest): List<EvaluationResult> {
            requests += request
            if (fail) error("boom")
            return listOf(EvaluationResult(request.evaluatorId, "Pass", 1.0, "ok", TokenUsage(1, 2, 3)))
        }
    }

    private fun layer(client: FakeClient, spans: FakeSpans, eval: FakeEval, policy: PollPolicy = PollPolicy(3, 0, 2, 0)) =
        SubmitAndCollect(client, spans, eval, policy) { }

    private val running = InspectionSnapshot(InspectionStatus.RUNNING)
    private val done = InspectionSnapshot(InspectionStatus.COMPLETED, JsonPrimitive("report"), "sess-1")

    @Test
    fun `polls until completed then collects spans and evaluations`() = runTest {
        val client = FakeClient(listOf(running, done))
        val eval = FakeEval()
        val run = layer(client, FakeSpans(listOf(listOf(span))), eval).run(submission, listOf(spec))
        assertTrue(run.collected)
        assertEquals(2, run.statusPolls)
        assertEquals("insp-1", run.inspectionId)
        assertEquals(listOf(span), eval.requests.single().spans)
        assertEquals("Pass", run.evaluations.single().label)
    }

    @Test
    fun `retries span collection until telemetry is ingested`() = runTest {
        val spans = FakeSpans(listOf(emptyList(), listOf(span)))
        val run = layer(FakeClient(listOf(done)), spans, FakeEval()).run(submission, listOf(spec))
        assertEquals(2, spans.calls)
        assertTrue(run.collected)
    }

    @Test
    fun `waits for the root agent span instead of taking a partial session (F-004)`() = runTest {
        val tool = Json.parseToJsonElement("""{"attributes":{"gen_ai.operation.name":"execute_tool"}}""")
        val root = Json.parseToJsonElement("""{"attributes":{"gen_ai.operation.name":"invoke_agent"}}""")
        val spans = FakeSpans(listOf(listOf(tool), listOf(tool, root)))
        val eval = FakeEval()
        layer(FakeClient(listOf(done)), spans, eval, PollPolicy(3, 0, 5, 0)).run(submission, listOf(spec))
        assertEquals(2, spans.calls, "a partial session without the root span is not accepted")
        assertEquals(listOf(tool, root), eval.requests.single().spans)
    }

    @Test
    fun `non terminal inspection times out and is not collected`() = runTest {
        val eval = FakeEval()
        val run = layer(FakeClient(listOf(running)), FakeSpans(listOf(emptyList())), eval).run(submission, listOf(spec))
        assertEquals(CollectionFailure.TIMED_OUT, run.failure)
        assertFalse(run.collected)
        assertEquals(3, run.statusPolls)
        assertTrue(eval.requests.isEmpty())
    }

    @Test
    fun `failed inspection is a failure and runs no evaluators`() = runTest {
        val failedSnap = InspectionSnapshot(InspectionStatus.FAILED, null, "sess-1")
        val eval = FakeEval()
        val run = layer(FakeClient(listOf(failedSnap)), FakeSpans(listOf(listOf(span))), eval).run(submission, listOf(spec))
        assertEquals(CollectionFailure.INSPECTION_FAILED, run.failure)
        assertFalse(run.collected)
        assertTrue(eval.requests.isEmpty())
    }

    @Test
    fun `submit failure is recorded without polling`() = runTest {
        val client = FakeClient(listOf(done), failSubmit = true)
        val run = layer(client, FakeSpans(listOf(emptyList())), FakeEval()).run(submission)
        assertEquals(CollectionFailure.SUBMIT_FAILED, run.failure)
        assertNull(run.inspectionId)
        assertEquals(0, client.polls)
    }

    @Test
    fun `missing spans with evaluators requested is a failure`() = runTest {
        val run = layer(FakeClient(listOf(done)), FakeSpans(listOf(emptyList())), FakeEval()).run(submission, listOf(spec))
        assertEquals(CollectionFailure.NO_SPANS, run.failure)
    }

    @Test
    fun `evaluator call failure is reported as an error result not dropped`() = runTest {
        val run = layer(FakeClient(listOf(done)), FakeSpans(listOf(listOf(span))), FakeEval(fail = true)).run(submission, listOf(spec))
        assertTrue(run.evaluations.single().isError)
    }

    @Test
    fun `submission rejects blank ids and non positive repeat`() {
        assertTrue(runCatching { Submission("", testScenario("s"), 1) }.isFailure)
        assertTrue(runCatching { Submission("r", testScenario("s"), 0) }.isFailure)
    }

    private class RecordingClient(private val sessions: List<String?>) : InspectionClientPort {
        val submitted = mutableListOf<Submission>()
        override suspend fun submit(submission: Submission): InspectionHandle {
            submitted += submission
            return InspectionHandle("insp-${submitted.size}")
        }
        override suspend fun status(handle: InspectionHandle) =
            InspectionSnapshot(InspectionStatus.COMPLETED, JsonPrimitive("r"), sessions[handle.inspectionId.removePrefix("insp-").toInt() - 1])
    }

    private fun sharedTurn(id: String) = Submission(
        "run-1",
        testScenario(id).copy(session = nl.vintik.examspector.eval.scenario.ScenarioSession(nl.vintik.examspector.eval.scenario.SessionMode.SHARED, "g")),
        1,
    )

    @Test
    fun `plain submission never carries a session id`() = runTest {
        val client = RecordingClient(listOf("s-1"))
        SubmitAndCollect(client, FakeSpans(listOf(listOf(span))), FakeEval(), PollPolicy(2, 0, 1, 0)) { }.run(submission)
        assertNull(client.submitted.single().continuedSessionId)
    }

    @Test
    fun `shared turns pass the first turn session to later turns`() = runTest {
        val client = RecordingClient(listOf("sess-A", "sess-A"))
        val runs = SubmitAndCollect(client, FakeSpans(listOf(listOf(span))), FakeEval(), PollPolicy(2, 0, 1, 0)) { }
            .runSharedSession(listOf(sharedTurn("MT-A"), sharedTurn("MT-B")))
        assertEquals(listOf(null, "sess-A"), client.submitted.map { it.continuedSessionId })
        assertTrue(runs.all { it.collected })
    }

    @Test
    fun `later shared turn is not submitted when no session id came back`() = runTest {
        val client = RecordingClient(listOf(null, "x"))
        val runs = SubmitAndCollect(client, FakeSpans(listOf(listOf(span))), FakeEval(), PollPolicy(2, 0, 1, 0)) { }
            .runSharedSession(listOf(sharedTurn("MT-A"), sharedTurn("MT-B")))
        assertEquals(1, client.submitted.size)
        assertEquals(CollectionFailure.SESSION_UNAVAILABLE, runs[1].failure)
        assertFalse(runs[1].collected)
    }

    @Test
    fun `only a SHARED scenario may continue a session`() {
        assertTrue(runCatching { Submission("r", testScenario("X"), 1, "sess") }.isFailure)
    }
}
