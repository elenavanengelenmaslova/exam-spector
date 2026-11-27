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

class ToolArgumentValidityEvaluatorTest {

    private val fetchTool = "fetch___fetch_reference_chunk"
    private val validateTool = "validate___validate_question_structure"
    private val goodQuestion = """{"stem":"S","format":"MULTIPLE_CHOICE","options":[{"id":"A","text":"t","isCorrect":true},{"id":"B","text":"u","isCorrect":false}]}"""
    private val goodRevalidate = """{"question":{"stem":"S","format":"MULTIPLE_CHOICE","options":[{"id":"A","text":"t","isCorrect":true,"explanation":"e"}]},
        "changes":[{"target":"stem","what":"w","why":"y"}],"citations":[{"chunkId":"c-1","supports":"s"}],
        "agentFindings":[{"dimension":"FACTUAL_CORRECTNESS","finding":"f","resolved":true,"reason":"r"}]}""".replace("\n", "")
    private val inspectionId = "abcdefghijklmnopqrstuv"

    private fun run(level: String = "SESSION", vararg spans: String): JsonObject =
        Json.parseToJsonElement(EvaluatorRunner(ToolArgumentValidityEvaluator()).run(SpanFixtures.request(level, *spans))) as JsonObject

    private fun label(o: JsonObject) = o["label"]!!.jsonPrimitive.content
    private fun explanation(o: JsonObject) = o["explanation"]!!.jsonPrimitive.content

    private fun call(tool: String, args: String?, id: String = "s1") = SpanFixtures.toolSpan(tool, id, arguments = args)

    @Test
    fun `passes valid arguments for all four tools`() {
        val out = run(spans = arrayOf(
            call(REVIEW_TOOL, goodQuestion, "s1"),
            call(validateTool, goodQuestion, "s2"),
            call(fetchTool, """{"inspectionId":"$inspectionId","chunkId":"chunk.1_a-b"}""", "s3"),
            call(REVALIDATE_TOOL, goodRevalidate, "s4"),
        ))
        assertEquals("PASS", label(out))
        assertTrue("4" in explanation(out))
    }

    @Test
    fun `passes arguments recorded as a JSON-encoded string`() {
        val encoded = "\"" + goodQuestion.replace("\"", "\\\"") + "\""
        assertEquals("PASS", label(run(spans = arrayOf(call(REVIEW_TOOL, encoded)))))
    }

    @Test
    fun `passes a session with no allowlisted tool call`() {
        assertEquals("PASS", label(run(spans = arrayOf(SpanFixtures.invokeAgent()))))
    }

    @Test
    fun `fails on a missing required field`() {
        val out = run(spans = arrayOf(call(REVIEW_TOOL, """{"stem":"S","format":"MULTIPLE_CHOICE"}""")))
        assertEquals("FAIL", label(out))
        assertTrue("options missing" in explanation(out))
    }

    @Test
    fun `fails on a wrong type and an unknown format value`() {
        val bad = """{"stem":"S","format":"TRUE_FALSE","options":[{"id":"A","text":"t","isCorrect":"yes"}]}"""
        val out = explanation(run(spans = arrayOf(call(validateTool, bad))))
        assertTrue("format not an allowed value" in out)
        assertTrue("options[0].isCorrect wrong type" in out)
    }

    @Test
    fun `revalidate requires option explanations`() {
        val noExplanation = goodRevalidate.replace(""","explanation":"e"""", "")
        val out = run(spans = arrayOf(call(REVALIDATE_TOOL, noExplanation)))
        assertEquals("FAIL", label(out))
        assertTrue("question.options[0].explanation missing" in explanation(out))
    }

    @Test
    fun `revalidate rejects an unknown finding dimension and a malformed citation id`() {
        val bad = goodRevalidate.replace("FACTUAL_CORRECTNESS", "VIBES").replace("c-1", "c#1")
        val out = explanation(run(spans = arrayOf(call(REVALIDATE_TOOL, bad))))
        assertTrue("agentFindings[0].dimension not an allowed value" in out)
        assertTrue("citations[0].chunkId malformed" in out)
    }

    @Test
    fun `fetch rejects ids the tool and policy forbid`() {
        listOf(
            """{"inspectionId":"$inspectionId","chunkId":"a/b"}""",
            """{"inspectionId":"$inspectionId","chunkId":"a b"}""",
            """{"inspectionId":"$inspectionId","chunkId":"a:b"}""",
            """{"inspectionId":"short","chunkId":"c1"}""",
            """{"inspectionId":"${inspectionId}.x","chunkId":"c1"}""",
            """{"chunkId":"c1"}""",
        ).forEach { args ->
            assertEquals("FAIL", label(run(spans = arrayOf(call(fetchTool, args)))), args)
        }
    }

    @Test
    fun `fails on missing or unparseable arguments`() {
        assertEquals("FAIL", label(run(spans = arrayOf(call(REVIEW_TOOL, null)))))
        assertEquals("FAIL", label(run(spans = arrayOf(call(REVIEW_TOOL, "not json")))))
        assertEquals("FAIL", label(run(spans = arrayOf(call(REVIEW_TOOL, "[1,2]")))))
    }

    @Test
    fun `a failed call with invalid arguments still fails`() {
        val span = SpanFixtures.toolSpan(REVIEW_TOOL, "s1", status = "error", arguments = """{"stem":"S"}""")
        assertEquals("FAIL", label(run(spans = arrayOf(span))))
    }

    @Test
    fun `tools outside the allowlist are not judged here`() {
        assertEquals("PASS", label(run(spans = arrayOf(call("some___shell", "garbage")))))
    }

    @Test
    fun `explanation is content-free`() {
        val bad = """{"stem":"SECRET-STEM","format":"SECRET-FORMAT","SECRET-KEY":"SECRET-VALUE","options":[{"id":"SECRET-ID","text":"SECRET-TEXT","isCorrect":"SECRET-BOOL"}]}"""
        val out = run(spans = arrayOf(call(REVIEW_TOOL, bad)))
        assertEquals("FAIL", label(out))
        assertTrue("SECRET" !in out.toString())
    }

    @Test
    fun `other levels are rejected`() {
        val out = run("TOOL_CALL", call(REVIEW_TOOL, goodQuestion))
        assertEquals("UNSUPPORTED_LEVEL", out["errorCode"]!!.jsonPrimitive.content)
    }
}
