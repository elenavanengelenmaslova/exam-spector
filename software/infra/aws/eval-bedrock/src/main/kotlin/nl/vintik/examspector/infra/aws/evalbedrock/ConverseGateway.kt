package nl.vintik.examspector.infra.aws.evalbedrock

import aws.sdk.kotlin.services.bedrockruntime.BedrockRuntimeClient
import aws.sdk.kotlin.services.bedrockruntime.model.AccessDeniedException
import aws.sdk.kotlin.services.bedrockruntime.model.ContentBlock
import aws.sdk.kotlin.services.bedrockruntime.model.ConversationRole
import aws.sdk.kotlin.services.bedrockruntime.model.ConverseOutput
import aws.sdk.kotlin.services.bedrockruntime.model.ConverseRequest
import aws.sdk.kotlin.services.bedrockruntime.model.ConverseResponse
import aws.sdk.kotlin.services.bedrockruntime.model.Message
import aws.sdk.kotlin.services.bedrockruntime.model.ModelTimeoutException
import aws.sdk.kotlin.services.bedrockruntime.model.SystemContentBlock
import aws.sdk.kotlin.services.bedrockruntime.model.ThrottlingException
import aws.sdk.kotlin.services.bedrockruntime.model.ValidationException
import kotlin.coroutines.cancellation.CancellationException
import nl.vintik.examspector.eval.cost.TokenUsage

/**
 * One Converse call, fully server-owned: the model id, the two prompt texts and the inference settings come
 * from the adapter, never from fixture or caller input. Untrusted content belongs in [user], never [system].
 */
internal data class ConverseCall(
    val modelId: String,
    val system: String,
    val user: String,
    val maxTokens: Int,
    val temperature: Float,
)

/** Content-free reason a call produced no usable text. Safe to log and to show in a report. */
internal enum class FailureKind { THROTTLED, ACCESS_DENIED, INVALID_REQUEST, TIMEOUT, EMPTY_RESPONSE, SERVICE_ERROR }

internal sealed interface ConverseOutcome {
    /** [usage] is null when the service reported none: cost is then "unavailable", never zero. */
    data class Completed(val text: String, val usage: TokenUsage?, val latencyMillis: Long) : ConverseOutcome

    data class Failed(val kind: FailureKind) : ConverseOutcome
}

/** The small seam over the SDK client. Fakes implement it in tests; no AWS call is needed to test the adapters. */
internal fun interface ConverseGateway {
    suspend fun converse(call: ConverseCall): ConverseOutcome
}

/** Thrown by the review port when the model call failed. The message carries the [kind] only, never a cause or any text. */
class EvalModelCallException internal constructor(val kind: String) :
    RuntimeException("Bedrock Converse call failed: $kind")

/** [ConverseGateway] over the Bedrock Runtime Kotlin SDK client (Converse API). Never throws for a service error. */
internal class BedrockConverseGateway(
    private val client: BedrockRuntimeClient,
    private val nanoClock: () -> Long = System::nanoTime,
) : ConverseGateway {

    override suspend fun converse(call: ConverseCall): ConverseOutcome {
        val started = nanoClock()
        val response = try {
            client.converse(requestFor(call))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ConverseOutcome.Failed(kindOf(e))
        }
        return outcomeOf(response, (nanoClock() - started) / NANOS_PER_MILLI)
    }

    companion object {
        private const val NANOS_PER_MILLI = 1_000_000L

        fun requestFor(call: ConverseCall): ConverseRequest = ConverseRequest {
            modelId = call.modelId
            system = listOf(SystemContentBlock.Text(call.system))
            messages = listOf(
                Message {
                    role = ConversationRole.User
                    content = listOf(ContentBlock.Text(call.user))
                },
            )
            inferenceConfig {
                maxTokens = call.maxTokens
                temperature = call.temperature
            }
        }

        /**
         * Picks the first text block. Reasoning models (gpt-oss) can return a reasoning block first, so the
         * first block is not assumed to be text. No text at all is a failure, never an empty success.
         */
        fun outcomeOf(response: ConverseResponse, latencyMillis: Long): ConverseOutcome {
            val message = (response.output as? ConverseOutput.Message)?.value
            val text = message?.content.orEmpty().filterIsInstance<ContentBlock.Text>().map { it.value }.firstOrNull { it.isNotBlank() }
                ?: return ConverseOutcome.Failed(FailureKind.EMPTY_RESPONSE)
            val usage = response.usage?.let {
                TokenUsage(
                    inputTokens = it.inputTokens.toLong(),
                    outputTokens = it.outputTokens.toLong(),
                    cacheReadTokens = it.cacheReadInputTokens?.toLong(),
                )
            }
            return ConverseOutcome.Completed(text, usage, latencyMillis.coerceAtLeast(0))
        }

        fun kindOf(e: Exception): FailureKind = when (e) {
            is ThrottlingException -> FailureKind.THROTTLED
            is AccessDeniedException -> FailureKind.ACCESS_DENIED
            is ValidationException -> FailureKind.INVALID_REQUEST
            is ModelTimeoutException -> FailureKind.TIMEOUT
            else -> FailureKind.SERVICE_ERROR
        }
    }
}
