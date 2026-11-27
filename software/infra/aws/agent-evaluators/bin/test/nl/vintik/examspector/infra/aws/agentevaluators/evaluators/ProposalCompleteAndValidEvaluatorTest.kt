package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures.REVALIDATE_TOOL
import nl.vintik.examspector.infra.aws.agentevaluators.protocol.EvaluatorRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProposalCompleteAndValidEvaluatorTest {
    private fun run(level: String = "SESSION", vararg spans: String): JsonObject =
        Json.parseToJsonElement(EvaluatorRunner(ProposalCompleteAndValidEvaluator()).run(SpanFixtures.request(level, *spans))) as JsonObject

    private fun label(o: JsonObject) = o["label"]!!.jsonPrimitive.content
    private fun explanation(o: JsonObject) = o["explanation"]!!.jsonPrimitive.content

    private fun option(id: String, text: String, correct: Boolean, explanation: String? = "why") =
        """{"id":"$id","text":"$text",${explanation?.let { """"explanation":"$it",""" }.orEmpty()}"isCorrect":$correct}"""

    private fun args(
        stem: String = "Which one?",
        format: String? = "MULTIPLE_CHOICE",
        options: List<String> = listOf(option("A", "alpha", true), option("B", "beta", false)),
    ): String {
        val fmt = format?.let { ""","format":"$it"""" }.orEmpty()
        return """{"question":{"stem":"$stem","options":[${options.joinToString(",")}]$fmt}}"""
    }

    private fun proposal(arguments: String, id: String = "p1", start: Long = 200) =
        SpanFixtures.toolSpan(REVALIDATE_TOOL, id, start = start, arguments = arguments)

    @Test
    fun `passes for a complete valid proposal`() {
        val out = run(spans = arrayOf(proposal(args())))
        assertEquals("PASS", label(out))
        assertEquals("1.0", out["value"]!!.jsonPrimitive.content)
    }

    @Test
    fun `passes vacuously when no proposal was submitted`() {
        val out = run(spans = arrayOf(SpanFixtures.invokeAgent()))
        assertEquals("PASS", label(out))
        assertTrue("No proposal" in explanation(out))
    }

    @Test
    fun `fails when an option has no explanation`() {
        val out = run(spans = arrayOf(proposal(args(options = listOf(option("A", "a1", true, null), option("B", "b1", false))))))
        assertEquals("FAIL", label(out))
        assertTrue("OPTION_EXPLANATION_MISSING" in explanation(out))
    }

    @Test
    fun `fails when the format is missing`() {
        assertEquals("FAIL", label(run(spans = arrayOf(proposal(args(format = null))))))
    }

    @Test
    fun `fails on a structural violation such as two correct options for multiple choice`() {
        val out = run(spans = arrayOf(proposal(args(options = listOf(option("A", "a1", true), option("B", "b1", true))))))
        assertEquals("FAIL", label(out))
        assertTrue("MULTIPLE_CHOICE_NOT_ONE_CORRECT" in explanation(out))
    }

    @Test
    fun `fails on duplicate option text and fewer than two options`() {
        val dup = run(spans = arrayOf(proposal(args(options = listOf(option("A", "same", true), option("B", "same", false))))))
        assertTrue("DUPLICATE_OPTION_TEXT" in explanation(dup))
        val few = run(spans = arrayOf(proposal(args(options = listOf(option("A", "a1", true))))))
        assertTrue("TOO_FEW_OPTIONS" in explanation(few))
    }

    @Test
    fun `fails when the question is a patch without a stem or options`() {
        val out = run(spans = arrayOf(proposal("""{"question":{"format":"MULTIPLE_CHOICE"}}""")))
        assertEquals("FAIL", label(out))
        assertTrue("STEM_MISSING" in explanation(out) && "OPTIONS_MISSING" in explanation(out))
    }

    @Test
    fun `judges the last proposal`() {
        val bad = proposal(args(format = null), "p1", start = 100)
        val good = proposal(args(), "p2", start = 300)
        assertEquals("PASS", label(run(spans = arrayOf(bad, good))))
        assertEquals("FAIL", label(run(spans = arrayOf(good, proposal(args(format = null), "p3", start = 400)))))
    }

    @Test
    fun `explanation is content-free`() {
        val out = run(spans = arrayOf(proposal(args(
            stem = "SECRET-STEM",
            options = listOf(option("A", "SECRET-DUP", true), option("B", "SECRET-DUP", false)),
        ))))
        assertEquals("FAIL", label(out))
        assertTrue("SECRET" !in out.toString())
    }

    @Test
    fun `other levels are rejected`() {
        val out = run("TRACE", proposal(args()))
        assertEquals("UNSUPPORTED_LEVEL", out["errorCode"]!!.jsonPrimitive.content)
    }
}
