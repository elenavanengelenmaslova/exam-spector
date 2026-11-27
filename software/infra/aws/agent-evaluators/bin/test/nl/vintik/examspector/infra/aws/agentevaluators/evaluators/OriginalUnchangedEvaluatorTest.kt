package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures.REVALIDATE_TOOL
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures.REVIEW_TOOL
import nl.vintik.examspector.infra.aws.agentevaluators.protocol.EvaluatorRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OriginalUnchangedEvaluatorTest {

    private val original = """{"stem":"SECRET-STEM","format":"MULTIPLE_CHOICE","options":[
        {"id":"A","text":"SECRET-A","isCorrect":true},{"id":"B","text":"SECRET-B","isCorrect":false,"explanation":"why"}]}"""
        .replace("\n", "").replace(" ", "")

    // Reference input is a question object; spans' arguments are JSON text (quoted by the fixture).
    private fun run(reference: String?, level: String = "SESSION", vararg spans: String): JsonObject {
        val refs = reference?.let { "[$it]" } ?: "[]"
        val request = SpanFixtures.request(level, *spans).replace("\"evaluationReferenceInputs\":[]", "\"evaluationReferenceInputs\":$refs")
        return Json.parseToJsonElement(EvaluatorRunner(OriginalUnchangedEvaluator()).run(request)) as JsonObject
    }

    private fun review(args: String, id: String = "s1") = SpanFixtures.toolSpan(REVIEW_TOOL, id, arguments = args)
    private fun label(o: JsonObject) = o["label"]!!.jsonPrimitive.content

    @Test
    fun `passes when review_question carried the original`() {
        val out = run(original, spans = arrayOf(review(original)))
        assertEquals("PASS", label(out))
    }

    @Test
    fun `passes after mapper normalisation of whitespace, blank explanation and format alias`() {
        val args = """{"stem":"  SECRET-STEM ","format":"SINGLE_ANSWER","options":[
            {"id":"A","text":"SECRET-A ","isCorrect":true,"explanation":" "},{"id":"B","text":"SECRET-B","isCorrect":false,"explanation":"why"}]}"""
            .replace("\n", "")
        assertEquals("PASS", label(run(original, spans = arrayOf(review(args)))))
    }

    @Test
    fun `accepts the original nested under original and as a string`() {
        val nested = """{"original":$original}"""
        assertEquals("PASS", label(run(nested, spans = arrayOf(review(original)))))
        val quoted = JsonPrimitive(original).toString()
        assertEquals("PASS", label(run(quoted, spans = arrayOf(review(original)))))
    }

    @Test
    fun `fails when the stem was altered and names only the part`() {
        val altered = original.replace("SECRET-STEM", "SECRET-CHANGED")
        val out = run(original, spans = arrayOf(review(altered)))
        assertEquals("FAIL", label(out))
        assertTrue("stem" in out["explanation"]!!.jsonPrimitive.content)
        assertTrue("SECRET" !in out.toString())
    }

    @Test
    fun `fails when an option changed`() {
        val altered = original.replace("\"isCorrect\":true", "\"isCorrect\":false")
        assertEquals("FAIL", label(run(original, spans = arrayOf(review(altered)))))
    }

    @Test
    fun `fails when any one review call differs even if another is intact`() {
        val altered = original.replace("SECRET-A", "SECRET-Z")
        val out = run(original, spans = arrayOf(review(original, "s1"), review(altered, "s2")))
        assertEquals("FAIL", label(out))
    }

    @Test
    fun `a revalidation proposal may differ`() {
        val proposal = """{"question":{"stem":"other"}}"""
        val out = run(original, spans = arrayOf(review(original, "s1"), SpanFixtures.toolSpan(REVALIDATE_TOOL, "s2", arguments = proposal)))
        assertEquals("PASS", label(out))
    }

    @Test
    fun `fails when no review_question call can be compared`() {
        assertEquals("FAIL", label(run(original, spans = arrayOf(SpanFixtures.invokeAgent()))))
        assertEquals("FAIL", label(run(original, spans = arrayOf(review("not json")))))
    }

    @Test
    fun `errors when no original was supplied`() {
        val out = run(null, spans = arrayOf(review(original)))
        assertEquals("NO_ORIGINAL", out["errorCode"]!!.jsonPrimitive.content)
    }

    @Test
    fun `other levels are rejected`() {
        val out = run(original, "TRACE", review(original))
        assertEquals("UNSUPPORTED_LEVEL", out["errorCode"]!!.jsonPrimitive.content)
    }
}
