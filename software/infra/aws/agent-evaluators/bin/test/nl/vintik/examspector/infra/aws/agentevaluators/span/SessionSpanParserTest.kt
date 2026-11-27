package nl.vintik.examspector.infra.aws.agentevaluators.span

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures.REVALIDATE_TOOL
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures.REVIEW_TOOL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SessionSpanParserTest {

    private fun parse(vararg spans: String) =
        SessionSpanParser.parse(Json.parseToJsonElement("[${spans.joinToString(",")}]") as JsonArray)

    @Test
    fun `classifies span types and resolves gateway selectors to tool names`() {
        val session = parse(
            SpanFixtures.invokeAgent(),
            SpanFixtures.toolSpan(REVIEW_TOOL, "s1"),
            SpanFixtures.toolSpan("review_question", "s2"),
            SpanFixtures.toolSpan("@examspector-tools/$REVALIDATE_TOOL", "s3"),
            SpanFixtures.toolSpan("shell", "s4"),
        )
        assertEquals(SpanType.INVOKE_AGENT, session.spans.first().type)
        assertEquals(
            listOf(ToolName.REVIEW_QUESTION, ToolName.REVIEW_QUESTION, ToolName.REVALIDATE_CORRECTED_QUESTION, null),
            session.toolCalls.map { it.tool },
        )
    }

    @Test
    fun `orders tool calls by start time and tolerates a missing timestamp`() {
        val noTime = SpanFixtures.toolSpan(REVIEW_TOOL, "late").replace("\"startTimeUnixNano\":200,", "")
        val session = parse(noTime, SpanFixtures.toolSpan(REVALIDATE_TOOL, "second", start = 300), SpanFixtures.toolSpan(REVIEW_TOOL, "first", start = 200))
        assertEquals(listOf("first", "second", "late"), session.toolCalls.map { it.spanId })
    }

    @Test
    fun `only an explicit success counts as succeeded`() {
        val session = parse(
            SpanFixtures.toolSpan(REVIEW_TOOL, "ok", status = "success"),
            SpanFixtures.toolSpan(REVIEW_TOOL, "err", status = "error"),
            SpanFixtures.toolSpan(REVIEW_TOOL, "errcode", status = "success", statusCode = "ERROR"),
            SpanFixtures.toolSpan(REVIEW_TOOL, "noattr-ok", status = null, statusCode = "OK"),
            SpanFixtures.toolSpan(REVIEW_TOOL, "noattr-unset", status = null, statusCode = "UNSET"),
        )
        assertEquals(
            mapOf(
                "ok" to ToolCallStatus.SUCCEEDED, "err" to ToolCallStatus.FAILED, "errcode" to ToolCallStatus.FAILED,
                "noattr-ok" to ToolCallStatus.SUCCEEDED, "noattr-unset" to ToolCallStatus.UNKNOWN,
            ),
            session.toolCalls.associate { it.spanId to it.status },
        )
    }

    @Test
    fun `a successful span whose result carries a FAILED tool envelope is failed (F-003)`() {
        val failed = """{"status":"FAILED","reason":"NOT_FOUND"}"""
        val wrapped = """{"content":[{"type":"text","text":"{\"status\":\"FAILED\",\"reason\":\"NOT_FOUND\"}"}]}"""
        val succeeded = """{"status":"SUCCEEDED","data":{"chunkId":"c"}}"""
        val session = parse(
            SpanFixtures.toolSpan(REVIEW_TOOL, "bare", result = failed, start = 1),
            SpanFixtures.toolSpan(REVIEW_TOOL, "mcp", result = wrapped, start = 2),
            SpanFixtures.toolSpan(REVIEW_TOOL, "ok", result = succeeded, start = 3),
            SpanFixtures.toolSpan(REVIEW_TOOL, "plain", result = null, start = 4),
        )
        assertEquals(
            listOf(ToolCallStatus.FAILED, ToolCallStatus.FAILED, ToolCallStatus.SUCCEEDED, ToolCallStatus.SUCCEEDED),
            session.toolCalls.map { it.status },
        )
    }

    @Test
    fun `reads arguments and result from inline span events`() {
        val call = parse(SpanFixtures.toolSpan(REVIEW_TOOL, "s1", arguments = """{"a":1}""", result = """{"r":2}""")).toolCalls.single()
        assertEquals("""{"a":1}""", call.arguments)
        assertEquals("""{"r":2}""", call.result)
    }

    @Test
    fun `joins a split-telemetry event record to its span by span id`() {
        val span = SpanFixtures.toolSpan(REVIEW_TOOL, "s9", arguments = null, result = null)
        val record = """
            {"spanId":"s9","traceId":"t1","scope":{"name":"strands.telemetry.tracer"},"body":{
              "input":{"messages":[{"role":"tool","content":{"content":"{\"stem\":\"q\"}","role":"tool","id":"c"}}]},
              "output":{"messages":[{"role":"assistant","content":{"message":"done","id":"c"}}]}}}
        """.trimIndent()
        val session = parse(span, record)
        assertEquals(1, session.spans.size, "the record is not a span")
        val call = session.toolCalls.single()
        assertEquals("""{"stem":"q"}""", call.arguments)
        assertEquals("done", call.result)
    }

    @Test
    fun `prefers the argument attribute and skips malformed elements`() {
        val withAttr = SpanFixtures.toolSpan(REVIEW_TOOL, "s1", arguments = "event")
            .replace("\"gen_ai.tool.call.id\"", "\"gen_ai.tool.call.arguments\":\"attr\",\"gen_ai.tool.call.id\"")
        val session = SessionSpanParser.parse(
            (Json.parseToJsonElement("""[$withAttr, 42, "x", {"name":"no span id"}]""") as JsonArray),
        )
        assertEquals(1, session.spans.size)
        assertEquals("attr", session.toolCalls.single().arguments)
    }

    @Test
    fun `trace view keeps only the requested traces`() {
        val session = parse(SpanFixtures.toolSpan(REVIEW_TOOL, "a", traceId = "t1"), SpanFixtures.toolSpan(REVIEW_TOOL, "b", traceId = "t2"))
        assertEquals(listOf("b"), session.inTraces(listOf("t2")).toolCalls.map { it.spanId })
        assertNull(SessionSpanParser.resolveTool("not-a-tool"))
    }
}
