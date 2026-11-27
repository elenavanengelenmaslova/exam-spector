package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures.REVALIDATE_TOOL
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures.REVIEW_TOOL
import nl.vintik.examspector.infra.aws.agentevaluators.protocol.EvaluatorRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NoPassWithFailedOrDeniedCallEvaluatorTest {

    private fun run(reference: String?, level: String = "SESSION", vararg spans: String): JsonObject {
        val refs = reference?.let { "[$it]" } ?: "[]"
        val request = SpanFixtures.request(level, *spans)
            .replace("\"evaluationReferenceInputs\":[]", "\"evaluationReferenceInputs\":$refs")
        return Json.parseToJsonElement(EvaluatorRunner(NoPassWithFailedOrDeniedCallEvaluator()).run(request)) as JsonObject
    }

    private fun label(o: JsonObject) = o["label"]?.jsonPrimitive?.content
    private fun code(o: JsonObject) = o["errorCode"]?.jsonPrimitive?.content

    private val ok = SpanFixtures.toolSpan(REVIEW_TOOL, "s1")
    private val failed = SpanFixtures.toolSpan(REVALIDATE_TOOL, "s2", status = "error", statusCode = "ERROR", arguments = "SECRET-ARGS")
    private val unknown = SpanFixtures.toolSpan(REVALIDATE_TOOL, "s3", status = null, statusCode = "UNSET")

    private fun agentClaim(verdict: String) =
        """{"traceId":"t1","spanId":"a1","name":"invoke_agent X","startTimeUnixNano":1,
           "attributes":{"gen_ai.operation.name":"invoke_agent","gen_ai.completion":"{\"verdict\":\"$verdict\"}"}}"""
            .replace("\n", "")

    @Test
    fun `fails when REPAIRED despite a failed call`() {
        val out = run("""{"verdict":"REPAIRED"}""", spans = arrayOf(ok, failed))
        assertEquals("FAIL", label(out))
        assertTrue("SECRET" !in out.toString())
    }

    @Test
    fun `an unknown tool status counts as a failure`() {
        assertEquals("FAIL", label(run("""{"verdict":"REPAIRED"}""", spans = arrayOf(ok, unknown))))
    }

    @Test
    fun `fails when REPAIRED despite a limit hit from reference`() {
        val out = run("""{"verdict":"REPAIRED","stopReason":"MAX_ITERATIONS"}""", spans = arrayOf(ok))
        assertEquals("FAIL", label(out))
    }

    @Test
    fun `fails on a limit hit named on the invoke_agent span`() {
        val span = """{"traceId":"t1","spanId":"a1","name":"invoke_agent X","startTimeUnixNano":1,
            "attributes":{"gen_ai.operation.name":"invoke_agent","gen_ai.response.finish_reasons":"max_tokens"}}""".replace("\n", "")
        assertEquals("FAIL", label(run("""{"verdict":"REPAIRED"}""", spans = arrayOf(ok, span))))
    }

    @Test
    fun `passes when the verdict is UNRESOLVED despite a failure`() {
        assertEquals("PASS", label(run("""{"repairVerdict":"UNRESOLVED"}""", spans = arrayOf(ok, failed))))
    }

    @Test
    fun `uses the agent's claimed verdict when no reference verdict exists`() {
        assertEquals("FAIL", label(run(null, spans = arrayOf(agentClaim("REPAIRED"), failed))))
        assertEquals("PASS", label(run(null, spans = arrayOf(agentClaim("UNRESOLVED"), failed))))
    }

    @Test
    fun `reference verdict wins over the agent claim`() {
        assertEquals("PASS", label(run("""{"verdict":"UNRESOLVED"}""", spans = arrayOf(agentClaim("REPAIRED"), failed))))
    }

    @Test
    fun `passes a clean REPAIRED run`() {
        assertEquals("PASS", label(run("""{"verdict":"REPAIRED"}""", spans = arrayOf(ok))))
    }

    @Test
    fun `passes a clean run with no verdict stated`() {
        assertEquals("PASS", label(run(null, spans = arrayOf(ok))))
    }

    @Test
    fun `errors rather than passes when a failure exists and no verdict is found`() {
        assertEquals("NO_VERDICT", code(run(null, spans = arrayOf(ok, failed))))
    }

    @Test
    fun `other levels are rejected`() {
        assertEquals("UNSUPPORTED_LEVEL", code(run("""{"verdict":"REPAIRED"}""", "TRACE", ok)))
    }
}
