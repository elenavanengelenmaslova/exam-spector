package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures
import nl.vintik.examspector.infra.aws.agentevaluators.protocol.EvaluatorRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TerminatedWithinLimitsEvaluatorTest {

    private val second = 1_000_000_000L

    private fun agent(durationSeconds: Long, sessionSecret: String = "s1") = """
        {"traceId":"t1","spanId":"a1","name":"invoke_agent ExamSpector","startTimeUnixNano":0,
         "endTimeUnixNano":${durationSeconds * second},"status":{"code":"OK"},
         "attributes":{"gen_ai.operation.name":"invoke_agent","session.id":"$sessionSecret"}}
    """.trimIndent()

    private fun chat(id: String, outputTokens: Int? = 100) = """
        {"traceId":"t1","spanId":"$id","name":"chat","startTimeUnixNano":10,"endTimeUnixNano":20,"status":{"code":"OK"},
         "attributes":{"gen_ai.operation.name":"chat"${outputTokens?.let { ""","gen_ai.usage.output_tokens":$it""" }.orEmpty()}}}
    """.trimIndent()

    private fun chats(n: Int, tokens: Int? = 100) = (1..n).map { chat("c$it", tokens) }.toTypedArray()

    private fun run(evaluator: TerminatedWithinLimitsEvaluator, level: String = "SESSION", vararg spans: String): JsonObject =
        Json.parseToJsonElement(EvaluatorRunner(evaluator).run(SpanFixtures.request(level, *spans))) as JsonObject

    private fun label(o: JsonObject) = o["label"]!!.jsonPrimitive.content
    private fun explanation(o: JsonObject) = o["explanation"]!!.jsonPrimitive.content

    private val default = TerminatedWithinLimitsEvaluator()

    @Test
    fun `passes inside every limit`() {
        val out = run(default, spans = arrayOf(agent(60), *chats(5)))
        assertEquals("PASS", label(out))
    }

    @Test
    fun `passes exactly at every limit`() {
        val out = run(default, spans = arrayOf(agent(240), *chats(20, tokens = 800)))
        assertEquals("PASS", label(out))
    }

    @Test
    fun `fails one iteration over the limit`() {
        val out = run(default, spans = arrayOf(agent(60), *chats(21)))
        assertEquals("FAIL", label(out))
        assertTrue("iterations 21 > 20" in explanation(out))
    }

    @Test
    fun `fails when generated tokens exceed the limit`() {
        val out = run(default, spans = arrayOf(agent(60), *chats(4, tokens = 4001)))
        assertEquals("FAIL", label(out))
        assertTrue("generated tokens" in explanation(out))
    }

    @Test
    fun `fails when the duration exceeds the timeout`() {
        val out = run(default, spans = arrayOf(agent(241), *chats(2)))
        assertEquals("FAIL", label(out))
        assertTrue("duration 241s > 240s" in explanation(out))
    }

    @Test
    fun `unavailable token usage is reported not assumed`() {
        val out = run(default, spans = arrayOf(agent(60), *chats(2, tokens = null)))
        assertEquals("PASS", label(out))
        assertTrue("unavailable" in explanation(out))
    }

    @Test
    fun `fails when there is no completed invoke_agent span`() {
        val out = run(default, spans = chats(2))
        assertEquals("FAIL", label(out))
    }

    @Test
    fun `custom limits are honoured`() {
        val out = run(TerminatedWithinLimitsEvaluator(maxIterations = 2, maxTokens = 50, timeoutSeconds = 5), spans = arrayOf(agent(6), *chats(3)))
        assertEquals("FAIL", label(out))
        val text = explanation(out)
        assertTrue("iterations 3 > 2" in text && "generated tokens 300 > 50" in text && "duration 6s > 5s" in text)
    }

    @Test
    fun `environment overrides fall back to the template defaults`() {
        val fromEnv = TerminatedWithinLimitsEvaluator.fromEnvironment(mapOf("HARNESS_MAX_ITERATIONS" to "3", "HARNESS_MAX_TOKENS" to "junk"))
        assertEquals("FAIL", label(run(fromEnv, spans = arrayOf(agent(1), *chats(4)))))
        assertEquals("PASS", label(run(TerminatedWithinLimitsEvaluator.fromEnvironment(emptyMap()), spans = arrayOf(agent(1), *chats(4)))))
    }

    @Test
    fun `explanation is content-free`() {
        val out = run(default, spans = arrayOf(agent(60, sessionSecret = "SECRET-SESSION"), SpanFixtures.toolSpan(SpanFixtures.REVIEW_TOOL, "s1", arguments = "SECRET-STEM", result = "SECRET-RESULT"), *chats(1)))
        assertTrue("SECRET" !in out.toString())
    }

    @Test
    fun `other levels are rejected`() {
        val out = run(default, "TRACE", agent(60))
        assertEquals("UNSUPPORTED_LEVEL", out["errorCode"]!!.jsonPrimitive.content)
    }
}
