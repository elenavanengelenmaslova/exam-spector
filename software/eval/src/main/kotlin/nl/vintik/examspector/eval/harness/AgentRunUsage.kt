package nl.vintik.examspector.eval.harness

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.cost.CostRole
import nl.vintik.examspector.eval.cost.Phase
import nl.vintik.examspector.eval.cost.TokenUsage
import nl.vintik.examspector.eval.cost.UsageRecord

/**
 * What one agent run cost, as AWS measured it: token usage and wall-clock duration of the session.
 *
 * The source is the session's root `invoke_agent` span, written by the managed harness itself. It carries the
 * whole-session totals (`gen_ai.usage.input_tokens`, `output_tokens`, `cache_read_input_tokens`), and its start
 * and end times give the run's duration. In the first real capture (SCN-001) its totals equalled the sum of the
 * five model-call spans exactly (16,964 input, 1,231 output tokens), so nothing is double-counted by reading the
 * root span only. No runner change, no inspection API field and no content is involved: only numbers.
 *
 * [modelCalls] counts the Strands `chat` turns (the INTERNAL span of each pair, never the Bedrock CLIENT child).
 */
data class AgentRunUsage(
    val tokens: TokenUsage,
    /** Null when the root span has no usable start and end time. */
    val latencyMillis: Long?,
    val modelCalls: Int,
)

object AgentRunUsageReader {
    private const val INPUT = "gen_ai.usage.input_tokens"
    private const val INPUT_ALT = "gen_ai.usage.prompt_tokens"
    private const val OUTPUT = "gen_ai.usage.output_tokens"
    private const val CACHE_READ = "gen_ai.usage.cache_read_input_tokens"
    private const val PROVIDER = "gen_ai.provider.name"
    private const val OPERATION = "gen_ai.operation.name"
    private const val BEDROCK_CLIENT_PROVIDER = "aws.bedrock"

    /** Null when there is no root agent span with input and output token counts: usage is then unavailable, never zero. */
    fun read(spans: List<JsonElement>): AgentRunUsage? {
        val root = spans.firstOrNull(::isRootAgentSpan) as? JsonObject ?: return null
        val attributes = root["attributes"] as? JsonObject ?: return null
        val input = attributes.long(INPUT) ?: attributes.long(INPUT_ALT) ?: return null
        val output = attributes.long(OUTPUT) ?: return null
        val start = root.long("startTimeUnixNano")
        val end = root.long("endTimeUnixNano")
        val latency = if (start != null && end != null && end >= start) (end - start) / NANOS_PER_MILLI else null
        return AgentRunUsage(TokenUsage(input, output, attributes.long(CACHE_READ)), latency, modelCalls(spans))
    }

    private fun modelCalls(spans: List<JsonElement>): Int = spans.count { span ->
        val attributes = (span as? JsonObject)?.get("attributes") as? JsonObject ?: return@count false
        attributes.text(OPERATION) == "chat" && attributes.text(PROVIDER) != BEDROCK_CLIENT_PROVIDER
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.content
    private fun JsonObject.long(key: String): Long? = text(key)?.toLongOrNull()?.takeIf { it >= 0 }
    private const val NANOS_PER_MILLI = 1_000_000L
}

/**
 * Records the run's measured usage as AGENT cost, phase `agent-run`. When the spans carry no usage the record is
 * still written, with no usage, so the report says "token usage not reported" instead of silently omitting the agent.
 * Returns the usage so the caller can also record latency.
 */
fun CostLedger.recordAgentRun(run: CollectedRun): AgentRunUsage? {
    val usage = AgentRunUsageReader.read(run.spans)
    record(UsageRecord(CostRole.AGENT, AGENT_RUN_PHASE, usage?.tokens))
    return usage
}

val AGENT_RUN_PHASE = Phase("agent-run")
