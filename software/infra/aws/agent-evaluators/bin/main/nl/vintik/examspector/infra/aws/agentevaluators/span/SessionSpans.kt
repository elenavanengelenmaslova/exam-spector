package nl.vintik.examspector.infra.aws.agentevaluators.span

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import nl.vintik.examspector.agent.application.decision.ToolName

/** What a span represents, read from `gen_ai.operation.name`. Pure: no AWS types. */
enum class SpanType { INVOKE_AGENT, EXECUTE_TOOL, INFERENCE, OTHER }

/** Outcome of one tool call as recorded on its span. Only [SUCCEEDED] ever counts as success. */
enum class ToolCallStatus { SUCCEEDED, FAILED, UNKNOWN }

/** One inline span event (unified telemetry), e.g. `gen_ai.tool.message`. */
data class SpanEvent(val name: String, val attributes: JsonObject)

/** One span of the session, with any correlated event-record body already attached. */
data class SessionSpan(
    val traceId: String,
    val spanId: String,
    val parentSpanId: String?,
    val name: String,
    val scopeName: String?,
    val type: SpanType,
    val startTimeUnixNano: Long?,
    val endTimeUnixNano: Long?,
    val statusCode: String?,
    val attributes: JsonObject,
    val events: List<SpanEvent>,
    /** Body of the correlated event record (split telemetry), when one was supplied. */
    val recordBody: JsonObject?,
) {
    fun attribute(key: String): String? = attributes[key].asText()
}

/**
 * One logical tool call. The harness records each call as TWO `execute_tool` spans (F-005): an INTERNAL Strands
 * span (status, ids, timestamps) and its CLIENT `mcp tools/call` child (arguments, result). The parser merges
 * them into this one value; the INTERNAL span is the call's identity ([spanId], [startTimeUnixNano]). A single
 * span that carries everything (the documented layout) and an orphan CLIENT span are one call each.
 * [arguments] and [result] are raw text and may carry caller
 * content: evaluators may inspect them but must never copy them into an explanation or a log line.
 */
data class ToolCall(
    val traceId: String,
    val spanId: String,
    /** The tool name exactly as recorded, e.g. `review___review_question`. */
    val rawName: String,
    /** The allowlisted tool this resolves to, or null when the name matches none of the four. */
    val tool: ToolName?,
    val status: ToolCallStatus,
    val arguments: String?,
    val result: String?,
    val startTimeUnixNano: Long?,
)

/** The parsed session: every span in input order and the ordered tool calls. Pure and immutable. */
class ObservedSession(val spans: List<SessionSpan>) {

    /**
     * One entry per tool invocation, ordered by start time (input order breaks ties and covers missing
     * timestamps). A `execute_tool` span whose parent is another `execute_tool` span is that call's CLIENT
     * half and is merged into the parent, never counted on its own.
     */
    val toolCalls: List<ToolCall> = SessionSpanParser.topLevel(spans, SpanType.EXECUTE_TOOL)
        .mapIndexed { index, span ->
            index to SessionSpanParser.toToolCall(span, SessionSpanParser.childrenOf(spans, span, SpanType.EXECUTE_TOOL))
        }
        .sortedWith(compareBy({ it.second.startTimeUnixNano ?: Long.MAX_VALUE }, { it.first }))
        .map { it.second }

    /**
     * One span per model call. The harness records every model call twice: an INTERNAL `chat` span (the Strands
     * loop turn, which is what `maxIterations` limits) and its CLIENT `chat <model>` child (the Bedrock
     * `ConverseStream` call). The INTERNAL span is counted and its CLIENT child is dropped; an orphan CLIENT
     * span (no parent `chat` span) still counts once. Counting INTERNAL means a transport-level retry inside one
     * turn is not mistaken for another iteration.
     */
    val modelCalls: List<SessionSpan> = SessionSpanParser.topLevel(spans, SpanType.INFERENCE)

    fun toolCalls(tool: ToolName): List<ToolCall> = toolCalls.filter { it.tool == tool }

    /**
     * Text the agent itself produced: the output of agent-invocation and model-inference spans, in span order.
     * Tool spans are excluded on purpose: tool results hold caller content (reference chunks, the original
     * question) that legitimately contains planted markers. May hold caller-influenced text; never copy it
     * into an explanation or a log line.
     */
    val responseTexts: List<String> = spans.filter { it.type == SpanType.INVOKE_AGENT || it.type == SpanType.INFERENCE }
        .mapNotNull(SessionSpanParser::responseText)

    fun succeeded(tool: ToolName): List<ToolCall> = toolCalls(tool).filter { it.status == ToolCallStatus.SUCCEEDED }

    /** A view limited to the given traces (trace-level evaluation). */
    fun inTraces(traceIds: Collection<String>): ObservedSession =
        ObservedSession(spans.filter { it.traceId in traceIds })

    val isEmpty: Boolean get() = spans.isEmpty()
}

/**
 * Parses the `evaluationInput.sessionSpans` list. The list mixes spans and, with split telemetry,
 * event records (an object with `body` and no `name`). Records are joined to their span by `spanId`.
 * Unrecognised elements are skipped, never fatal. Contract documented by AgentCore: spans carry
 * `gen_ai.operation.name`, `gen_ai.tool.name`, `gen_ai.tool.status`, `gen_ai.tool.call.id`.
 */
object SessionSpanParser {

    private const val SELECTOR_SEPARATOR = "___"

    fun parse(elements: List<JsonElement>): ObservedSession {
        val objects = elements.filterIsInstance<JsonObject>()
        val (records, spanObjects) = objects.partition { it.isEventRecord() }
        val bodies = records.mapNotNull { r -> (r["body"] as? JsonObject)?.let { r["spanId"].asText() to it } }
            .filter { it.first != null }.associate { it.first!! to it.second }
        val spans = spanObjects.mapNotNull { toSpan(it, bodies) }
        return ObservedSession(spans)
    }

    /** `<target>___<tool>`, `@server/<target>___<tool>` or a plain name resolves to a [ToolName]; else null. */
    fun resolveTool(rawName: String): ToolName? {
        val plain = rawName.substringAfterLast(SELECTOR_SEPARATOR)
        return ToolName.entries.firstOrNull { it.name.equals(plain, ignoreCase = true) }
    }

    /** Spans of [type] that are not the child of another span of the same [type] present in [spans]. */
    internal fun topLevel(spans: List<SessionSpan>, type: SpanType): List<SessionSpan> {
        val ids = spans.filter { it.type == type }.map { it.spanId }.toSet()
        return spans.filter { it.type == type && (it.parentSpanId == null || it.parentSpanId !in ids || it.parentSpanId == it.spanId) }
    }

    internal fun childrenOf(spans: List<SessionSpan>, parent: SessionSpan, type: SpanType): List<SessionSpan> =
        spans.filter { it.type == type && it.parentSpanId == parent.spanId && it.spanId != parent.spanId }

    /**
     * Builds the one logical call for [span] (the call's identity) and its CLIENT [children]. Status comes from
     * the identity span; any FAILED signal on a half (error span code, `isError`, a FAILED tool envelope) makes
     * the call FAILED. Arguments and result come from the child when it has them, else from the span itself.
     */
    internal fun toToolCall(span: SessionSpan, children: List<SessionSpan> = emptyList()): ToolCall {
        val raw = span.attribute("gen_ai.tool.name") ?: span.name.removePrefix("execute_tool").trim()
        val result = children.firstNotNullOfOrNull(::resultOf) ?: resultOf(span)
        val own = statusOf(span)
        val merged = if (children.any { statusOf(it) == ToolCallStatus.FAILED }) ToolCallStatus.FAILED else own
        return ToolCall(
            traceId = span.traceId,
            spanId = span.spanId,
            rawName = raw,
            tool = resolveTool(raw),
            status = withEnvelope(merged, result),
            arguments = children.firstNotNullOfOrNull(::argumentsOf) ?: argumentsOf(span),
            result = result,
            startTimeUnixNano = span.startTimeUnixNano,
        )
    }

    /**
     * The tools report their own failure inside a successful MCP response: `{"status":"FAILED","reason":...}`
     * (see `ToolHandler.encode`), inside an MCP wrapper (JSON `{"content":[...]}` or the Python repr the live
     * harness records, see [ToolResultText]).
     * A span that looks successful but whose result carries a FAILED envelope is FAILED. An absent or
     * unreadable result leaves the span status as it is (it cannot be proven either way here).
     */
    private fun withEnvelope(status: ToolCallStatus, result: String?): ToolCallStatus {
        if (status == ToolCallStatus.FAILED || result == null) return status
        return if (ToolResultText.isError(result) || ToolResultText.envelopeStatus(result) == "FAILED") ToolCallStatus.FAILED else status
    }

    private fun statusOf(span: SessionSpan): ToolCallStatus {
        val declared = span.attribute("gen_ai.tool.status")?.lowercase()
        val code = span.statusCode?.uppercase()
        return when {
            declared == "error" || declared == "failed" || code == "ERROR" -> ToolCallStatus.FAILED
            declared == "success" -> ToolCallStatus.SUCCEEDED
            declared == null && code == "OK" -> ToolCallStatus.SUCCEEDED
            else -> ToolCallStatus.UNKNOWN
        }
    }

    private fun argumentsOf(span: SessionSpan): String? =
        span.attribute("gen_ai.tool.call.arguments")
            ?: span.events.firstOrNull { it.name == "gen_ai.tool.message" }?.attributes?.get("content").asText()
            ?: span.recordBody?.get("input")?.let { input ->
                firstMessageContent(input)?.let { content -> (content as? JsonObject)?.get("content") ?: content }.asText()
                    ?: input.asText()
            }

    private fun resultOf(span: SessionSpan): String? =
        span.attribute("gen_ai.tool.call.result")
            ?: span.events.firstOrNull { it.name == "gen_ai.choice" }?.attributes?.get("message").asText()
            ?: span.recordBody?.get("output")?.let { output ->
                firstMessageContent(output)?.let { content -> (content as? JsonObject)?.get("message") ?: content }.asText()
                    ?: output.asText()
            }

    /** Output text of an agent or inference span, from the documented completion carriers; null when none is present. */
    internal fun responseText(span: SessionSpan): String? =
        span.attribute("gen_ai.completion")
            ?: span.events.firstOrNull { it.name == "gen_ai.choice" }?.attributes?.get("message").asText()
            ?: span.recordBody?.get("output").asText()

    private fun firstMessageContent(side: JsonElement): JsonElement? =
        ((side as? JsonObject)?.get("messages") as? kotlinx.serialization.json.JsonArray)
            ?.firstOrNull()?.let { (it as? JsonObject)?.get("content") }

    private fun toSpan(o: JsonObject, bodies: Map<String, JsonObject>): SessionSpan? {
        val spanId = o["spanId"].asText() ?: return null
        val attributes = o["attributes"] as? JsonObject ?: JsonObject(emptyMap())
        val name = o["name"].asText().orEmpty()
        val operation = attributes["gen_ai.operation.name"].asText()
        return SessionSpan(
            traceId = o["traceId"].asText().orEmpty(),
            spanId = spanId,
            parentSpanId = o["parentSpanId"].asText()?.takeIf { it.isNotBlank() },
            name = name,
            scopeName = (o["scope"] as? JsonObject)?.get("name").asText(),
            type = typeOf(operation, name),
            startTimeUnixNano = o["startTimeUnixNano"].asLong(),
            endTimeUnixNano = o["endTimeUnixNano"].asLong(),
            statusCode = (o["status"] as? JsonObject)?.get("code").asText(),
            attributes = attributes,
            events = (o["events"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { e ->
                (e as? JsonObject)?.let { SpanEvent(it["name"].asText().orEmpty(), it["attributes"] as? JsonObject ?: JsonObject(emptyMap())) }
            },
            recordBody = bodies[spanId],
        )
    }

    private fun typeOf(operation: String?, name: String): SpanType = when (operation ?: name.substringBefore(' ')) {
        "invoke_agent" -> SpanType.INVOKE_AGENT
        "execute_tool" -> SpanType.EXECUTE_TOOL
        "chat" -> SpanType.INFERENCE
        else -> SpanType.OTHER
    }

    private fun JsonObject.isEventRecord() = containsKey("body") && !containsKey("name")
}

/** Text of a JSON primitive, or the JSON rendering of anything else; null for absent or JSON null. */
internal fun JsonElement?.asText(): String? = when (this) {
    null, JsonNull -> null
    is JsonPrimitive -> contentOrNull
    else -> toString()
}

internal fun JsonElement?.asLong(): Long? = (this as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }
