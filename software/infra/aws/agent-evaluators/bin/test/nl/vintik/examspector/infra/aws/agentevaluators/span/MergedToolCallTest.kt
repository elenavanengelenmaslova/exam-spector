package nl.vintik.examspector.infra.aws.agentevaluators.span

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** F-005: the INTERNAL `execute_tool` span and its CLIENT `mcp tools/call` child are one logical call. */
class MergedToolCallTest {

    private fun session(vararg spans: String) =
        SessionSpanParser.parse(Json.parseToJsonElement("[${spans.joinToString(",")}]") as JsonArray)

    private fun internal(id: String = "i1", status: String? = "success", code: String = "OK") = """
        {"traceId":"t","spanId":"$id","parentSpanId":"p","name":"execute_tool a___review_question","startTimeUnixNano":10,
         "status":{"code":"$code"},"attributes":{"gen_ai.operation.name":"execute_tool","gen_ai.tool.name":"a___review_question"
         ${status?.let { ""","gen_ai.tool.status":"$it"""" }.orEmpty()}}}
    """.trimIndent()

    private fun client(result: String?, parent: String? = "i1", code: String = "OK", args: String = "{\\\"stem\\\":\\\"x\\\"}") = """
        {"traceId":"t","spanId":"c1",${parent?.let { "\"parentSpanId\":\"$it\"," }.orEmpty()}"name":"mcp tools/call a___review_question",
         "startTimeUnixNano":11,"status":{"code":"$code"},"attributes":{"gen_ai.operation.name":"execute_tool",
         "gen_ai.tool.name":"a___review_question","gen_ai.tool.call.arguments":"$args"
         ${result?.let { ""","gen_ai.tool.call.result":"$it"""" }.orEmpty()}}}
    """.trimIndent()

    private fun repr(inner: String, isError: Boolean = false) =
        "meta=None content=[TextContent(type='text', text='$inner', annotations=None, meta=None)] structuredContent=None isError=${if (isError) "True" else "False"}"
            .replace("\\", "\\\\").replace("\"", "\\\"")

    @Test
    fun `internal plus client child is one call with the internal identity, child arguments and result`() {
        val calls = session(internal(), client(repr("""{"status":"SUCCEEDED","data":{"reviewed":true}}"""))).toolCalls
        val call = calls.single()
        assertEquals("i1", call.spanId)
        assertEquals(10L, call.startTimeUnixNano)
        assertEquals(ToolCallStatus.SUCCEEDED, call.status)
        assertNotNull(call.arguments)
        assertNotNull(call.result)
    }

    @Test
    fun `a FAILED tool envelope in the child makes the merged call FAILED (F-003 on the merged result)`() {
        val call = session(internal(), client(repr("""{"status":"FAILED","reason":"X"}"""))).toolCalls.single()
        assertEquals(ToolCallStatus.FAILED, call.status)
    }

    @Test
    fun `an MCP isError result is FAILED`() {
        val call = session(internal(), client(repr("""{"status":"SUCCEEDED","data":{}}""", isError = true))).toolCalls.single()
        assertEquals(ToolCallStatus.FAILED, call.status)
    }

    @Test
    fun `an errored child span makes the merged call FAILED`() {
        assertEquals(ToolCallStatus.FAILED, session(internal(), client(null, code = "ERROR")).toolCalls.single().status)
    }

    @Test
    fun `an unknown status on the internal span is never SUCCEEDED, whatever the child says`() {
        val call = session(internal(status = null, code = "UNSET"), client(repr("""{"status":"SUCCEEDED","data":{}}"""))).toolCalls.single()
        assertEquals(ToolCallStatus.UNKNOWN, call.status)
    }

    @Test
    fun `an orphan client span counts as one call`() {
        assertEquals(1, session(client(repr("""{"status":"SUCCEEDED","data":{}}"""), parent = "gone")).toolCalls.size)
        assertEquals(1, session(client(repr("""{"status":"SUCCEEDED","data":{}}"""), parent = null)).toolCalls.size)
    }

    @Test
    fun `a single span carrying everything is still one call`() {
        val single = """
            {"traceId":"t","spanId":"s","name":"execute_tool a___review_question","startTimeUnixNano":1,"status":{"code":"OK"},
             "attributes":{"gen_ai.operation.name":"execute_tool","gen_ai.tool.name":"a___review_question","gen_ai.tool.status":"success",
             "gen_ai.tool.call.arguments":"{}","gen_ai.tool.call.result":"{\"ok\":true}"}}
        """.trimIndent()
        val call = session(single).toolCalls.single()
        assertEquals(ToolCallStatus.SUCCEEDED, call.status)
        assertEquals("{}", call.arguments)
    }

    @Test
    fun `python repr escapes are undone before the envelope is read`() {
        val inner = """{"status":"SUCCEEDED","data":{"text":"it's \"fine\""}}"""
        val body = ToolResultText.body(
            "meta=None content=[TextContent(type='text', text='" + inner.replace("\\", "\\\\").replace("'", "\\'") +
                "', annotations=None, meta=None)] structuredContent=None isError=False",
        )
        assertEquals("it's \"fine\"", (body as kotlinx.serialization.json.JsonObject)["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun `two model-call spans of one turn are one model call`() {
        fun chat(id: String, parent: String?, name: String) = """
            {"traceId":"t","spanId":"$id",${parent?.let { "\"parentSpanId\":\"$it\"," }.orEmpty()}"name":"$name","startTimeUnixNano":1,
             "attributes":{"gen_ai.operation.name":"chat"}}
        """.trimIndent()
        assertEquals(1, session(chat("a", "loop", "chat"), chat("b", "a", "chat model")).modelCalls.size)
        assertEquals(1, session(chat("b", "gone", "chat model")).modelCalls.size)
    }
}
