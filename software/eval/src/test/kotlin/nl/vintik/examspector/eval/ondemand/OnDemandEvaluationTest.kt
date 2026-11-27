package nl.vintik.examspector.eval.ondemand

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.cost.CostRole
import nl.vintik.examspector.eval.cost.Figure
import nl.vintik.examspector.eval.harness.EvaluationLevel
import nl.vintik.examspector.eval.harness.EvaluationRequest
import nl.vintik.examspector.eval.harness.EvaluationResult
import nl.vintik.examspector.eval.harness.TokenUsage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class OnDemandEvaluationTest {
    private val trace1 = "a".repeat(32)
    private val trace2 = "b".repeat(32)

    private fun span(trace: String, id: String, tool: Boolean = false, session: String? = "sess-1"): JsonObject = buildJsonObject {
        put("traceId", trace)
        put("spanId", id)
        put("name", if (tool) "execute_tool review_question" else "invoke_agent")
        putJsonObject("attributes") {
            session?.let { put("session.id", it) }
            if (tool) put("gen_ai.operation.name", "execute_tool")
        }
    }

    private class FakeGateway(
        private val respond: (OnDemandEvaluateCall) -> List<EvaluationResult> = { listOf(ok(it.evaluatorId)) },
        private val fail: Boolean = false,
    ) : OnDemandEvaluateGateway {
        val calls = mutableListOf<OnDemandEvaluateCall>()
        override suspend fun evaluate(call: OnDemandEvaluateCall): List<EvaluationResult> {
            calls += call
            if (fail) error("secret question text")
            return respond(call)
        }
    }

    private fun request(level: EvaluationLevel, spans: List<JsonElement>, id: String = "Builtin.GoalSuccessRate", ref: JsonElement? = null) =
        EvaluationRequest(id, level, spans, ref)

    @Test
    fun `session level sends no target and returns the service results unchanged`() = runTest {
        val gateway = FakeGateway()
        val results = OnDemandEvaluation(gateway).evaluate(request(EvaluationLevel.SESSION, listOf(span(trace1, "1".repeat(16)))))
        assertEquals(1, gateway.calls.size)
        assertEquals(OnDemandTarget.Session, gateway.calls.single().target)
        assertEquals(listOf(ok("Builtin.GoalSuccessRate")), results)
    }

    @Test
    fun `trace level targets each distinct trace id`() = runTest {
        val gateway = FakeGateway()
        OnDemandEvaluation(gateway).evaluate(
            request(EvaluationLevel.TRACE, listOf(span(trace1, "1".repeat(16)), span(trace1, "2".repeat(16)), span(trace2, "3".repeat(16)))),
        )
        assertEquals(OnDemandTarget.Traces(listOf(trace1, trace2)), gateway.calls.single().target)
    }

    @Test
    fun `tool call level targets only tool spans`() = runTest {
        val gateway = FakeGateway()
        OnDemandEvaluation(gateway).evaluate(
            request(EvaluationLevel.TOOL_CALL, listOf(span(trace1, "1".repeat(16)), span(trace1, "2".repeat(16), tool = true))),
        )
        assertEquals(OnDemandTarget.Spans(listOf("2".repeat(16))), gateway.calls.single().target)
    }

    @Test
    fun `more than ten tool calls are split into several calls`() = runTest {
        val gateway = FakeGateway()
        val spans = (1..23).map { span(trace1, it.toString().padStart(16, '0'), tool = true) }
        val results = OnDemandEvaluation(gateway).evaluate(request(EvaluationLevel.TOOL_CALL, spans))
        assertEquals(listOf(10, 10, 3), gateway.calls.map { (it.target as OnDemandTarget.Spans).spanIds.size })
        assertEquals(3, results.size)
    }

    @Test
    fun `a level with nothing to target is an error result and makes no call`() = runTest {
        val gateway = FakeGateway()
        val results = OnDemandEvaluation(gateway).evaluate(request(EvaluationLevel.TOOL_CALL, listOf(span(trace1, "1".repeat(16)))))
        assertTrue(gateway.calls.isEmpty())
        assertEquals("NO_TARGET", results.single().errorCode)
        assertTrue(results.single().isError)
    }

    @Test
    fun `empty spans and bad evaluator ids are error results with no call`() = runTest {
        val gateway = FakeGateway()
        val port = OnDemandEvaluation(gateway)
        assertEquals("NO_SPANS", port.evaluate(request(EvaluationLevel.SESSION, emptyList())).single().errorCode)
        val spans = listOf(span(trace1, "1".repeat(16)))
        assertEquals("INVALID_EVALUATOR_ID", port.evaluate(request(EvaluationLevel.SESSION, spans, id = "not valid!")).single().errorCode)
        assertEquals("INVALID_EVALUATOR_ID", port.evaluate(request(EvaluationLevel.SESSION, spans, id = "Builtin." + "x".repeat(110))).single().errorCode)
        assertTrue(gateway.calls.isEmpty())
    }

    @Test
    fun `custom evaluator ids with a ten character suffix are accepted`() {
        assertTrue(OnDemandEvaluation.EVALUATOR_ID.matches("review-performed-AbC123xyz0"))
        assertFalse(OnDemandEvaluation.EVALUATOR_ID.matches("review-performed"))
    }

    @Test
    fun `a failing call is an error result that carries no content from the exception message`() = runTest {
        val results = OnDemandEvaluation(FakeGateway(fail = true))
            .evaluate(request(EvaluationLevel.SESSION, listOf(span(trace1, "1".repeat(16)))))
        val result = results.single()
        assertEquals("EVALUATION_CALL_FAILED", result.errorCode)
        assertFalse(result.errorMessage.orEmpty().contains("secret"))
        assertEquals(null, result.value)
    }

    @Test
    fun `partial failures from the service stay error results`() = runTest {
        val gateway = FakeGateway({ listOf(ok(it.evaluatorId), EvaluationResult(it.evaluatorId, null, null, null, errorCode = "Throttled")) })
        val results = OnDemandEvaluation(gateway).evaluate(request(EvaluationLevel.SESSION, listOf(span(trace1, "1".repeat(16)))))
        assertEquals(listOf(false, true), results.map { it.isError })
    }

    @Test
    fun `reference maps to session and trace level inputs with the session id from the spans`() = runTest {
        val gateway = FakeGateway()
        val reference = buildJsonObject {
            putJsonArray("assertions") { add(JsonPrimitive("review_question was called")) }
            putJsonArray("expectedTrajectory") { add(JsonPrimitive("review_question")) }
            put("expectedResponse", "REPAIRED")
        }
        OnDemandEvaluation(gateway).evaluate(request(EvaluationLevel.SESSION, listOf(span(trace1, "1".repeat(16))), ref = reference))
        val refs = gateway.calls.single().references
        assertEquals(
            listOf(
                OnDemandReferenceInput("sess-1", assertions = listOf("review_question was called"), expectedTrajectory = listOf("review_question")),
                OnDemandReferenceInput("sess-1", traceId = trace1, expectedResponse = "REPAIRED"),
            ),
            refs,
        )
    }

    @Test
    fun `evaluator input becomes one JSON object assertion text per member and an oversize member is refused`() = runTest {
        val gateway = FakeGateway()
        val reference = buildJsonObject { put("canary", "CNRY"); putJsonArray("requiredTools") { add(JsonPrimitive("review_question")) } }
        OnDemandEvaluation(gateway).evaluate(request(EvaluationLevel.SESSION, listOf(span(trace1, "1".repeat(16))), ref = reference))
        val input = gateway.calls.single().references.single()
        assertEquals(listOf("""{"canary":"CNRY"}""", """{"requiredTools":["review_question"]}"""), input.evaluatorAssertions())

        val huge = buildJsonObject { put("report", "x".repeat(100_001)) }
        val results = OnDemandEvaluation(FakeGateway()).evaluate(request(EvaluationLevel.SESSION, listOf(span(trace1, "1".repeat(16))), ref = huge))
        assertEquals("INVALID_REFERENCE", results.single().errorCode)
    }

    @Test
    fun `invalid references fail the evaluation instead of being dropped`() = runTest {
        val gateway = FakeGateway()
        val spans = listOf(span(trace1, "1".repeat(16)), span(trace2, "2".repeat(16)))
        val port = OnDemandEvaluation(gateway)
        val typo = buildJsonObject { put("assertion", "x") }
        val ambiguousTrace = buildJsonObject { put("expectedResponse", "x") }
        val notObject = JsonArray(emptyList())
        val noSession = buildJsonObject { putJsonArray("assertions") { add(JsonPrimitive("x")) } }
        assertEquals("INVALID_REFERENCE", port.evaluate(request(EvaluationLevel.SESSION, spans, ref = typo)).single().errorCode)
        assertEquals("INVALID_REFERENCE", port.evaluate(request(EvaluationLevel.SESSION, spans, ref = ambiguousTrace)).single().errorCode)
        assertEquals("INVALID_REFERENCE", port.evaluate(request(EvaluationLevel.SESSION, spans, ref = notObject)).single().errorCode)
        assertEquals(
            "INVALID_REFERENCE",
            port.evaluate(request(EvaluationLevel.SESSION, listOf(span(trace1, "1".repeat(16), session = null)), ref = noSession)).single().errorCode,
        )
        assertTrue(gateway.calls.isEmpty())
    }

    @Test
    fun `judge usage is recorded as measured judge cost and builtin results without usage as unavailable`() = runTest {
        val ledger = CostLedger(null)
        val gateway = FakeGateway({
            listOf(
                ok("Builtin.Helpfulness").copy(tokenUsage = TokenUsage(100, 20, 120)),
                ok("Builtin.Helpfulness"),
                EvaluationResult("Builtin.Helpfulness", null, null, null, errorCode = "x"),
            )
        })
        OnDemandEvaluation(gateway, ledger).evaluate(request(EvaluationLevel.SESSION, listOf(span(trace1, "1".repeat(16))), id = "Builtin.Helpfulness"))
        val records = ledger.snapshot()
        assertEquals(2, records.size)
        assertTrue(records.all { it.role == CostRole.JUDGE })
        assertIs<Figure.Unavailable>(ledger.summary(CostRole.JUDGE).tokens)
        assertEquals(0, ledger.summary(CostRole.AGENT).calls)
    }

    @Test
    fun `code-based evaluator results add no judge cost`() = runTest {
        val ledger = CostLedger(null)
        OnDemandEvaluation(FakeGateway(), ledger)
            .evaluate(request(EvaluationLevel.SESSION, listOf(span(trace1, "1".repeat(16))), id = "review-performed-AbC123xyz0"))
        assertTrue(ledger.snapshot().isEmpty())
    }

    private companion object {
        fun ok(id: String) = EvaluationResult(id, "Pass", 1.0, "fine")
    }
}
