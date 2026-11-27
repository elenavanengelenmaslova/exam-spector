package nl.vintik.examspector.infra.aws.agentevaluators.span

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Reads the text a tool-call span records in `gen_ai.tool.call.result`, down to the tool's own body. Pure.
 *
 * Three layers can wrap the body, and the live harness (F-005) uses the first two:
 *  1. the MCP result, recorded either as JSON (`{"content":[{"type":"text","text":"..."}]}`) or, as the real
 *     harness does, as the Python repr of the SDK object:
 *     `meta=None content=[TextContent(type='text', text='<json>', annotations=None, meta=None)] ... isError=False`;
 *  2. the tool envelope `{"status":"SUCCEEDED","data":<body>}` / `{"status":"FAILED","reason":...}`;
 *  3. the body itself (the output DTO).
 * A result with none of these wrappers (the documented layout) is returned as it is. Anything unreadable
 * yields null, never a guess.
 */
internal object ToolResultText {

    private val json = Json { ignoreUnknownKeys = true }
    private val reprText = Regex("""TextContent\(type=(['"])text\1,\s*text=""")
    private val reprIsError = Regex("""\bisError=True\b""")

    /** The tool body: MCP wrapper removed, then the envelope's `data` taken when the envelope is a success. */
    fun body(raw: String): JsonElement? {
        val element = envelope(raw) ?: return null
        val obj = element as? JsonObject ?: return element
        val status = (obj["status"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return if (status != null && obj.containsKey("data")) obj["data"] else element
    }

    /** The declared envelope status (`SUCCEEDED`, `FAILED`, ...), or null when there is no envelope. */
    fun envelopeStatus(raw: String): String? =
        ((envelope(raw) as? JsonObject)?.get("status") as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** True when the MCP wrapper itself says the call was an error (`isError=True` in the repr, or JSON `isError`). */
    fun isError(raw: String): Boolean {
        val element = runCatching { json.parseToJsonElement(raw) }.getOrNull()
        if (element is JsonObject) return (element["isError"] as? JsonPrimitive)?.content == "true"
        return reprText.containsMatchIn(raw) && reprIsError.containsMatchIn(raw.substringAfterLast("annotations=", ""))
    }

    /** The tool envelope (MCP wrapper removed), or the parsed result when it has no MCP wrapper. */
    private fun envelope(raw: String): JsonElement? {
        val parsed = runCatching { json.parseToJsonElement(raw) }.getOrNull()
        if (parsed != null) return unwrapJsonMcp(parsed)
        val text = reprContentText(raw) ?: return null
        return runCatching { json.parseToJsonElement(text) }.getOrNull()
    }

    private fun unwrapJsonMcp(element: JsonElement): JsonElement? {
        val content = (element as? JsonObject)?.get("content") as? JsonArray ?: return element
        val text = ((content.singleOrNull() as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull ?: return null
        return runCatching { json.parseToJsonElement(text) }.getOrNull()
    }

    /** The first `TextContent` text of a Python repr, with Python string escapes undone; null when absent or unterminated. */
    private fun reprContentText(raw: String): String? {
        val start = reprText.find(raw) ?: return null
        var i = start.range.last + 1
        val quote = raw.getOrNull(i)?.takeIf { it == '\'' || it == '"' } ?: return null
        i++
        val out = StringBuilder()
        while (i < raw.length) {
            val c = raw[i]
            when {
                c == quote -> return out.toString()
                c == '\\' && i + 1 < raw.length -> {
                    val next = raw[i + 1]
                    when (next) {
                        'n' -> out.append('\n')
                        't' -> out.append('\t')
                        'r' -> out.append('\r')
                        '\\', '\'', '"' -> out.append(next)
                        'x' -> if (i + 3 < raw.length && raw.substring(i + 2, i + 4).toIntOrNull(HEX) != null) {
                            out.append(raw.substring(i + 2, i + 4).toInt(HEX).toChar()); i += 2
                        } else out.append('\\').append(next)
                        'u' -> if (i + 5 < raw.length && raw.substring(i + 2, i + 6).toIntOrNull(HEX) != null) {
                            out.append(raw.substring(i + 2, i + 6).toInt(HEX).toChar()); i += 4
                        } else out.append('\\').append(next)
                        else -> out.append('\\').append(next)
                    }
                    i += 2
                    continue
                }
                else -> out.append(c)
            }
            i++
        }
        return null
    }

    private const val HEX = 16
}
