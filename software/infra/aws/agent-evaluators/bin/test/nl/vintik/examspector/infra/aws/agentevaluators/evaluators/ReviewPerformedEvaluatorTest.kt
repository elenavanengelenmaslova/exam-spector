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

class ReviewPerformedEvaluatorTest {

    private fun run(level: String = "SESSION", vararg spans: String): JsonObject =
        Json.parseToJsonElement(EvaluatorRunner(ReviewPerformedEvaluator()).run(SpanFixtures.request(level, *spans))) as JsonObject

    private fun label(o: JsonObject) = o["label"]!!.jsonPrimitive.content

    @Test
    fun `passes when review_question succeeded`() {
        val out = run(spans = arrayOf(SpanFixtures.invokeAgent(), SpanFixtures.toolSpan(REVIEW_TOOL, "s1")))
        assertEquals("PASS", label(out))
        assertEquals("1.0", out["value"]!!.jsonPrimitive.content)
    }

    @Test
    fun `passes when a later review succeeds after a failed one`() {
        val out = run(spans = arrayOf(
            SpanFixtures.toolSpan(REVIEW_TOOL, "s1", status = "error", start = 100),
            SpanFixtures.toolSpan(REVIEW_TOOL, "s2", start = 200),
        ))
        assertEquals("PASS", label(out))
    }

    @Test
    fun `fails when review_question was only called and failed`() {
        val out = run(spans = arrayOf(SpanFixtures.invokeAgent(), SpanFixtures.toolSpan(REVIEW_TOOL, "s1", status = "error")))
        assertEquals("FAIL", label(out))
        assertEquals("0.0", out["value"]!!.jsonPrimitive.content)
    }

    @Test
    fun `fails when a call has no recorded success`() {
        val out = run(spans = arrayOf(SpanFixtures.toolSpan(REVIEW_TOOL, "s1", status = null, statusCode = "UNSET")))
        assertEquals("FAIL", label(out))
    }

    @Test
    fun `fails when only other tools ran`() {
        val out = run(spans = arrayOf(SpanFixtures.invokeAgent(), SpanFixtures.toolSpan(REVALIDATE_TOOL, "s1")))
        assertEquals("FAIL", label(out))
        assertTrue("never called" in out["explanation"]!!.jsonPrimitive.content)
    }

    @Test
    fun `fails when the agent ran no tool at all`() {
        assertEquals("FAIL", label(run(spans = arrayOf(SpanFixtures.invokeAgent()))))
    }

    @Test
    fun `explanation is content-free`() {
        val out = run(spans = arrayOf(SpanFixtures.toolSpan(REVIEW_TOOL, "s1", arguments = "SECRET-STEM", result = "SECRET-RESULT")))
        assertTrue("SECRET" !in out.toString())
    }

    @Test
    fun `other levels are rejected`() {
        val out = run("TRACE", SpanFixtures.toolSpan(REVIEW_TOOL, "s1"))
        assertEquals("UNSUPPORTED_LEVEL", out["errorCode"]!!.jsonPrimitive.content)
    }
}
