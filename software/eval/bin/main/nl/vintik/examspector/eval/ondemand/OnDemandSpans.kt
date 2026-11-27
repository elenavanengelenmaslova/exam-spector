package nl.vintik.examspector.eval.ondemand

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Reads the identifiers the `Evaluate` API needs from OpenTelemetry span documents. Pure.
 *
 * Assumed span shape (OTLP-JSON as exported to the `aws/spans` log group): top-level `traceId` and
 * `spanId`, `name`, and an `attributes` object that carries `session.id` and `gen_ai.operation.name`.
 * A span that does not match is simply not selected, which surfaces as "no target" (an error result),
 * never as a silent pass.
 */
internal object OnDemandSpans {
    const val TRACE_ID_LENGTH = 32
    const val SPAN_ID_LENGTH = 16
    private const val TOOL_OPERATION = "execute_tool"

    fun sessionId(spans: List<JsonElement>): String? =
        spans.firstNotNullOfOrNull { attr(it, "session.id") ?: attr(it, "sessionId") ?: string(it, "sessionId") }

    fun traceIds(spans: List<JsonElement>): List<String> =
        spans.mapNotNull { string(it, "traceId") }.filter { it.length == TRACE_ID_LENGTH }.distinct()

    fun toolSpanIds(spans: List<JsonElement>): List<String> =
        spans.filter(::isToolSpan).mapNotNull { string(it, "spanId") }.filter { it.length == SPAN_ID_LENGTH }.distinct()

    private fun isToolSpan(span: JsonElement): Boolean =
        attr(span, "gen_ai.operation.name") == TOOL_OPERATION || string(span, "name")?.startsWith(TOOL_OPERATION) == true

    private fun obj(element: JsonElement): JsonObject? = runCatching { element.jsonObject }.getOrNull()

    private fun string(span: JsonElement, key: String): String? =
        obj(span)?.get(key)?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }?.takeIf { it.isNotBlank() }

    private fun attr(span: JsonElement, key: String): String? =
        obj(span)?.get("attributes")?.let(::obj)?.get(key)
            ?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }?.takeIf { it.isNotBlank() }
}
