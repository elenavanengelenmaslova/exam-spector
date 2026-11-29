package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import kotlinx.serialization.json.Json
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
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

    /** The digest the tools return for the original, computed independently of the evaluator. */
    private fun digestOf(stem: String = "SECRET-STEM", textA: String = "SECRET-A", correctA: Boolean = true) = QuestionDigest.of(
        QuestionUnderReview(
            stem = stem,
            options = listOf(QuestionOption("A", textA, correctA), QuestionOption("B", "SECRET-B", !correctA, "why")),
            format = QuestionFormat.MULTIPLE_CHOICE,
        ),
    ).value

    // Reference input is a question object; since F-006/F-007 the evidence is the digest in each tool RESULT.
    private fun run(reference: String?, level: String = "SESSION", vararg spans: String): JsonObject {
        val refs = reference?.let { "[$it]" } ?: "[]"
        val request = SpanFixtures.request(level, *spans).replace("\"evaluationReferenceInputs\":[]", "\"evaluationReferenceInputs\":$refs")
        return Json.parseToJsonElement(EvaluatorRunner(OriginalUnchangedEvaluator()).run(request)) as JsonObject
    }

    private fun reviewResult(digest: String) =
        """{"status":"SUCCEEDED","data":{"reviewed":true,"digest":"$digest","report":{"assessments":[]},"violations":[]}}"""

    private fun structureResult(digest: String) =
        """{"status":"SUCCEEDED","data":{"valid":true,"violations":[],"digest":"$digest"}}"""

    private fun review(digest: String, id: String = "s1") =
        SpanFixtures.toolSpan(REVIEW_TOOL, id, arguments = """{"inspectionId":"abcdefghijklmnopqrstuv"}""", result = reviewResult(digest))

    private fun validate(digest: String, id: String = "s0") = SpanFixtures.toolSpan(
        "validate___validate_question_structure", id, arguments = """{"inspectionId":"abcdefghijklmnopqrstuv"}""", result = structureResult(digest),
    )

    private fun label(o: JsonObject) = o["label"]!!.jsonPrimitive.content

    @Test
    fun `passes when the review and validate results carry the digest of the original`() {
        val out = run(original, spans = arrayOf(validate(digestOf()), review(digestOf())))
        assertEquals("PASS", label(out))
    }

    @Test
    fun `passes after mapper normalisation of whitespace, blank explanation and format alias in the reference`() {
        val reference = """{"stem":"  SECRET-STEM ","format":"SINGLE_ANSWER","options":[
            {"id":"A","text":"SECRET-A ","isCorrect":true,"explanation":" "},{"id":"B","text":"SECRET-B","isCorrect":false,"explanation":"why"}]}"""
            .replace("\n", "")
        assertEquals("PASS", label(run(reference, spans = arrayOf(review(digestOf())))))
    }

    @Test
    fun `accepts the original nested under original and as a string`() {
        val nested = """{"original":$original}"""
        assertEquals("PASS", label(run(nested, spans = arrayOf(review(digestOf())))))
        val quoted = JsonPrimitive(original).toString()
        assertEquals("PASS", label(run(quoted, spans = arrayOf(review(digestOf())))))
    }

    @Test
    fun `fails when the reviewed question had a different stem - the F-007 case - and names no content`() {
        val out = run(original, spans = arrayOf(review(digestOf(stem = "SECRET-CHANGED"))))
        assertEquals("FAIL", label(out))
        assertTrue("digest differs" in out["explanation"]!!.jsonPrimitive.content)
        assertTrue("SECRET" !in out.toString())
        assertTrue(digestOf() !in out.toString() && digestOf(stem = "SECRET-CHANGED") !in out.toString(), "no digest value in the explanation")
    }

    @Test
    fun `fails when the reviewed question had a changed answer key`() {
        assertEquals("FAIL", label(run(original, spans = arrayOf(review(digestOf(correctA = false))))))
    }

    @Test
    fun `fails when any one result differs even if another is intact`() {
        val out = run(original, spans = arrayOf(review(digestOf(), "s1"), validate(digestOf(textA = "SECRET-Z"), "s2")))
        assertEquals("FAIL", label(out))
    }

    @Test
    fun `a revalidation proposal may differ`() {
        val proposal = """{"question":{"stem":"other"}}"""
        val out = run(original, spans = arrayOf(review(digestOf(), "s1"), SpanFixtures.toolSpan(REVALIDATE_TOOL, "s2", arguments = proposal)))
        assertEquals("PASS", label(out))
    }

    @Test
    fun `a validate result alone is not enough - the original must be shown to be reviewed`() {
        assertEquals("FAIL", label(run(original, spans = arrayOf(validate(digestOf())))))
    }

    @Test
    fun `fails when no result with a readable digest exists`() {
        assertEquals("FAIL", label(run(original, spans = arrayOf(SpanFixtures.invokeAgent()))))
        assertEquals("FAIL", label(run(original, spans = arrayOf(SpanFixtures.toolSpan(REVIEW_TOOL, "s1", result = "not json")))))
        assertEquals(
            "FAIL",
            label(run(original, spans = arrayOf(SpanFixtures.toolSpan(REVIEW_TOOL, "s1", result = """{"status":"FAILED","reason":"NOT_FOUND"}""")))),
        )
    }

    @Test
    fun `errors when no original was supplied or the reference is incomplete`() {
        val none = run(null, spans = arrayOf(review(digestOf())))
        assertEquals("NO_ORIGINAL", none["errorCode"]!!.jsonPrimitive.content)
        val incomplete = run("""{"stem":"SECRET-STEM"}""", spans = arrayOf(review(digestOf())))
        assertEquals("NO_ORIGINAL", incomplete["errorCode"]!!.jsonPrimitive.content)
    }

    @Test
    fun `other levels are rejected`() {
        val out = run(original, "TRACE", review(digestOf()))
        assertEquals("UNSUPPORTED_LEVEL", out["errorCode"]!!.jsonPrimitive.content)
    }
}
