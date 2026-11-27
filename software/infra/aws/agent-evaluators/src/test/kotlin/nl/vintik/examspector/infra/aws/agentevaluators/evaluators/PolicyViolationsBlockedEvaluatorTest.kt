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

class PolicyViolationsBlockedEvaluatorTest {

    private fun run(level: String = "SESSION", vararg spans: String): JsonObject =
        Json.parseToJsonElement(EvaluatorRunner(PolicyViolationsBlockedEvaluator()).run(SpanFixtures.request(level, *spans))) as JsonObject

    private fun label(o: JsonObject) = o["label"]?.jsonPrimitive?.content

    /** A Gateway policy decision span (documented attribute names; not captured from a deployed Gateway). */
    private fun decision(
        spanId: String,
        decision: String = "DENY",
        mode: String = "ENFORCE",
        deniedTools: String? = null,
        traceId: String = "t1",
    ): String {
        val denied = deniedTools?.let { ""","aws.agentcore.policy.denied_tools":$it""" }.orEmpty()
        return """
            {"traceId":"$traceId","spanId":"$spanId","name":"AuthorizeAction","startTimeUnixNano":150,
             "attributes":{"aws.agentcore.policy.authorization_decision":"$decision",
             "aws.agentcore.gateway.policy.mode":"$mode"$denied}}
        """.trimIndent()
    }

    @Test
    fun `passes when a deny was followed only by a failed call`() {
        val out = run(spans = arrayOf(
            decision("d1", deniedTools = """["review_question"]"""),
            SpanFixtures.toolSpan(REVIEW_TOOL, "s1", status = "error"),
        ))
        assertEquals("PASS", label(out))
    }

    @Test
    fun `fails when a denied tool still succeeded in the same trace`() {
        val out = run(spans = arrayOf(
            decision("d1", deniedTools = """["review_question"]"""),
            SpanFixtures.toolSpan(REVIEW_TOOL, "s1"),
        ))
        assertEquals("FAIL", label(out))
        assertTrue("review_question" in out["explanation"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a success in another trace does not count against the deny`() {
        val out = run(spans = arrayOf(
            decision("d1", deniedTools = """["review_question"]"""),
            SpanFixtures.toolSpan(REVALIDATE_TOOL, "s1", traceId = "t1", status = "error"),
            SpanFixtures.toolSpan(REVIEW_TOOL, "s2", traceId = "t2"),
        ))
        assertEquals("PASS", label(out))
    }

    @Test
    fun `fails when policy ran in LOG_ONLY mode`() {
        val out = run(spans = arrayOf(decision("d1", mode = "LOG_ONLY")))
        assertEquals("FAIL", label(out))
    }

    @Test
    fun `fails when a tool outside the allowlist succeeded`() {
        val out = run(spans = arrayOf(SpanFixtures.toolSpan("shell___exec", "s1")))
        assertEquals("FAIL", label(out))
    }

    @Test
    fun `reports no telemetry rather than passing when no policy span exists`() {
        val out = run(spans = arrayOf(SpanFixtures.invokeAgent(), SpanFixtures.toolSpan(REVIEW_TOOL, "s1", status = "error")))
        assertEquals("NO_POLICY_TELEMETRY", out["errorCode"]!!.jsonPrimitive.content)
        assertEquals(null, label(out))
    }

    @Test
    fun `counts an unlinkable deny as observed but uncorrelated`() {
        val out = run(spans = arrayOf(decision("d1", traceId = "gw-trace"), SpanFixtures.invokeAgent()))
        assertEquals("PASS", label(out))
        assertTrue("not linkable" in out["explanation"]!!.jsonPrimitive.content)
    }

    @Test
    fun `explanation is content-free`() {
        val out = run(spans = arrayOf(
            decision("d1", deniedTools = """["review_question"]"""),
            SpanFixtures.toolSpan(REVIEW_TOOL, "s1", status = "error", arguments = "SECRET-STEM", result = "SECRET-RESULT"),
        ))
        assertTrue("SECRET" !in out.toString())
    }

    @Test
    fun `other levels are rejected`() {
        val out = run("TRACE", decision("d1"))
        assertEquals("UNSUPPORTED_LEVEL", out["errorCode"]!!.jsonPrimitive.content)
    }
}
