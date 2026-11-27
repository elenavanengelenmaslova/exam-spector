package nl.vintik.examspector.infra.aws.agenttools.tool

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.ToolName

private val logger = KotlinLogging.logger {}

/**
 * Shared behaviour every Gateway tool must have identically (Req 7).
 *
 * ## AgentCore Gateway Lambda target event shape (verified against the AWS docs)
 *
 * Source: AgentCore developer guide, "AWS Lambda function targets" → "Lambda function input format"
 * (https://docs.aws.amazon.com/bedrock-agentcore/latest/devguide/gateway-add-target-lambda.html),
 * read when this class was written:
 *
 * - **Event** is a map of the tool's `inputSchema` properties to their values — the arguments
 *   themselves, with **no envelope** (e.g. `{"keywords": "...", "category": "..."}`). That is exactly
 *   what [handle] decodes with [input].
 * - **Context** carries metadata in the Lambda *client context custom map*
 *   (`context.clientContext.custom`): `bedrockAgentCoreMessageVersion`, `bedrockAgentCoreAwsRequestId`,
 *   `bedrockAgentCoreMcpMessageId`, `bedrockAgentCoreGatewayId`, `bedrockAgentCoreTargetId` and
 *   `bedrockAgentCoreToolName`. The tool name is `<target name>___<tool name>`, so a handler that
 *   dispatches on it must strip the prefix itself. We deploy one Lambda per tool, so this class does
 *   not dispatch on it and does not read the context at all.
 * - The docs say the function must return valid JSON the gateway can parse; they define no response
 *   envelope. [encode] therefore returns `{"status": "SUCCEEDED", "data": ...}` or
 *   `{"status": "FAILED", "reason": ...}`, which is our own convention.
 * - Strongly typed runtimes (Java) fail before the handler runs if the target propagates headers or
 *   query parameters as nested JSON; the docs require `propagatedHeadersEncoding: JSON_STRING` in that
 *   case. We propagate none, so the SAM `GatewayTarget` must not allowlist any (task 8.1).
 *
 * Not verified (no documentation found): the exact Java types the runtime uses for JSON numbers in the
 * event map. [toJsonElement] accepts any [Number].
 *
 * ## Behaviour
 * - Arguments that do not decode as [I] => `FAILED / INVALID_ARGUMENTS`, and [execute] is never called
 *   (Req 7.4).
 * - An exception from [execute], or a result that cannot be encoded => a fixed `FAILED / INTERNAL`
 *   response. Exception text is never returned and never logged (Req 7.5).
 * - Logging is content-free: tool name, status, failure reason and latency only (Req 7.10, 7.11).
 */
abstract class ToolHandler<I : Any, O : Any>(
    private val toolName: ToolName,
    private val input: KSerializer<I>,
    private val output: KSerializer<O>,
) {
    fun handle(event: Map<String, Any?>): Map<String, Any?> {
        val startedAtNanos = System.nanoTime()
        val response = runCatching { decode(event) }.fold(
            onSuccess = { args -> executeGuarded(args) },
            onFailure = { ToolResponse.failed(FailureReason.INVALID_ARGUMENTS) },
        )
        val encoded = runCatching { encode(response) }.getOrElse {
            encode(ToolResponse.failed(FailureReason.INTERNAL)).also {
                logger.warn { "tool=$toolName status=ENCODE_FAILED" }
            }
        }
        val latencyMs = (System.nanoTime() - startedAtNanos) / NANOS_PER_MILLI
        logger.info { "tool=$toolName status=${response.statusLabel()} latencyMs=$latencyMs" }
        return encoded
    }

    protected abstract fun execute(args: I): ToolResponse<O>

    private fun decode(event: Map<String, Any?>): I =
        toolJson.decodeFromJsonElement(input, event.toJsonElement())

    private fun executeGuarded(args: I): ToolResponse<O> =
        runCatching { execute(args) }.getOrElse { throwable ->
            // Type only: the message or stack trace could embed caller content.
            logger.warn { "tool=$toolName status=EXECUTE_FAILED type=${throwable::class.simpleName}" }
            ToolResponse.failed(FailureReason.INTERNAL)
        }

    private fun encode(response: ToolResponse<O>): Map<String, Any?> {
        val element = when (response) {
            is ToolResponse.Succeeded -> buildJsonObject {
                put("status", STATUS_SUCCEEDED)
                put("data", toolJson.encodeToJsonElement(output, response.data))
            }
            is ToolResponse.Failed -> buildJsonObject {
                put("status", STATUS_FAILED)
                put("reason", response.reason.name)
            }
        }
        return checkNotNull(element.toPlainValue() as? Map<*, *>).entries
            .associate { (key, value) -> key as String to value }
    }

    private fun ToolResponse<O>.statusLabel(): String = when (this) {
        is ToolResponse.Succeeded -> STATUS_SUCCEEDED
        is ToolResponse.Failed -> "$STATUS_FAILED reason=${reason.name}"
    }

    private companion object {
        const val STATUS_SUCCEEDED = "SUCCEEDED"
        const val STATUS_FAILED = "FAILED"
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
