package nl.vintik.examspector.infra.aws.agentevaluators.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures.REVIEW_TOOL
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.CodeEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationContext
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationLevel
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EvaluatorRunnerTest {

    private class Probe(
        override val supportedLevels: Set<EvaluationLevel> = setOf(EvaluationLevel.SESSION, EvaluationLevel.TRACE),
        val body: (EvaluationContext) -> EvaluationResult = { EvaluationResult.pass("ok") },
    ) : CodeEvaluator {
        override val name = "Probe"
        var seen: EvaluationContext? = null
        override fun evaluate(context: EvaluationContext): EvaluationResult { seen = context; return body(context) }
    }

    private fun obj(json: String) = Json.parseToJsonElement(json) as JsonObject
    private val spans = arrayOf(SpanFixtures.invokeAgent(), SpanFixtures.toolSpan(REVIEW_TOOL, "s1"))

    @Test
    fun `renders a scored response with label value and explanation`() {
        val out = obj(EvaluatorRunner(Probe()).run(SpanFixtures.request("SESSION", *spans)))
        assertEquals("PASS", out["label"]!!.jsonPrimitive.content)
        assertEquals("1.0", out["value"]!!.jsonPrimitive.content)
        assertEquals("ok", out["explanation"]!!.jsonPrimitive.content)
        assertNull(out["errorCode"])
    }

    @Test
    fun `renders only label when value and explanation are absent`() {
        val probe = Probe(body = { EvaluationResult.Scored("Good", null, null) })
        assertEquals("""{"label":"Good"}""", EvaluatorRunner(probe).run(SpanFixtures.request("SESSION", *spans)))
    }

    @Test
    fun `passes level target and reference inputs to the evaluator`() {
        val probe = Probe()
        EvaluatorRunner(probe).run(
            SpanFixtures.request(
                "TRACE", *spans, target = """{"traceIds":["t1"],"spanIds":[]}""",
            ).replace("\"evaluationReferenceInputs\":[]", "\"evaluationReferenceInputs\":[{\"x\":1}]"),
        )
        val seen = probe.seen!!
        assertEquals(EvaluationLevel.TRACE, seen.level)
        assertEquals(listOf("t1"), seen.target!!.traceIds)
        assertEquals(1, seen.referenceInputs.size)
    }

    @Test
    fun `ground truth sent as JSON object assertions is delivered as reference objects`() {
        val probe = Probe()
        val entry = """{"context":{"spanContext":{"sessionId":"s"}},"assertions":[{"text":"{\"canary\":\"CNRY\"}"},"{\"verdict\":\"REPAIRED\"}",{"text":"Agent used review_question"},{"text":"{not json"}]}"""
        EvaluatorRunner(probe).run(
            SpanFixtures.request("SESSION", *spans)
                .replace("\"evaluationReferenceInputs\":[]", "\"evaluationReferenceInputs\":[$entry]"),
        )
        val seen = probe.seen!!.referenceInputs
        assertEquals(3, seen.size)
        assertEquals("CNRY", (seen[1] as kotlinx.serialization.json.JsonObject)["canary"]!!.jsonPrimitive.content)
        assertEquals("REPAIRED", (seen[2] as kotlinx.serialization.json.JsonObject)["verdict"]!!.jsonPrimitive.content)
    }

    @Test
    fun `session level has no target`() {
        val probe = Probe()
        EvaluatorRunner(probe).run(SpanFixtures.request("SESSION", *spans))
        assertNull(probe.seen!!.target)
    }

    @Test
    fun `unsupported level is an error, never a pass`() {
        val out = obj(EvaluatorRunner(Probe(setOf(EvaluationLevel.SESSION))).run(SpanFixtures.request("TOOL_CALL", *spans)))
        assertEquals(EvaluatorErrorCodes.UNSUPPORTED_LEVEL, out["errorCode"]!!.jsonPrimitive.content)
        assertNull(out["label"])
    }

    @Test
    fun `malformed input yields an error response and never throws`() {
        listOf(
            "not json", "[]", """{}""", """{"evaluationLevel":"WHAT"}""",
            """{"evaluationLevel":"SESSION"}""", """{"evaluationLevel":"SESSION","evaluationInput":{}}""",
        ).forEach { bad ->
            val out = obj(EvaluatorRunner(Probe()).run(bad))
            assertEquals(EvaluatorErrorCodes.MALFORMED_REQUEST, out["errorCode"]!!.jsonPrimitive.content, bad)
        }
    }

    @Test
    fun `an empty span list is NO_SPANS, not a verdict`() {
        val out = obj(EvaluatorRunner(Probe()).run(SpanFixtures.request("SESSION")))
        assertEquals(EvaluatorErrorCodes.NO_SPANS, out["errorCode"]!!.jsonPrimitive.content)
    }

    @Test
    fun `an exception in the evaluator becomes a content-free error`() {
        val probe = Probe(body = { error("secret question text") })
        val raw = EvaluatorRunner(probe).run(SpanFixtures.request("SESSION", *spans))
        assertEquals(EvaluatorErrorCodes.EVALUATOR_ERROR, obj(raw)["errorCode"]!!.jsonPrimitive.content)
        assertTrue("secret" !in raw, "the exception message must not leak into the response")
    }
}
