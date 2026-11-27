package nl.vintik.examspector.infra.aws.agentorchestrator

import aws.sdk.kotlin.services.bedrockagentcore.BedrockAgentCoreClient
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlock
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessBedrockApiFormat
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessBedrockModelConfig
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessMessage
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessModelConfiguration
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessConversationRole
import aws.sdk.kotlin.services.bedrockagentcore.model.InternalServerException
import aws.sdk.kotlin.services.bedrockagentcore.model.InvokeHarnessRequest
import aws.sdk.kotlin.services.bedrockagentcore.model.InvokeHarnessStreamOutput
import aws.sdk.kotlin.services.bedrockagentcore.model.RuntimeClientError
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import nl.vintik.examspector.agent.application.port.AgentPort
import nl.vintik.examspector.agent.application.port.AgentRequest
import nl.vintik.examspector.agent.application.port.AgentSession
import nl.vintik.examspector.agent.application.port.AgentTranscript

private val logger = KotlinLogging.logger {}

/**
 * [AgentPort] over the Kotlin AWS SDK's streamed `InvokeHarness` (Req 10.1-10.5, 10.8, 10.9).
 *
 * The request is built from server-owned values only: the harness ARN and endpoint (`qualifier`) and the
 * explicit limits from [HarnessConfig], the generated `runtimeSessionId`, and one user message holding the
 * structured question JSON from [AgentRequestBuilder.userMessage]. `model` (except the eval-only [EvalModelOverride], off by default), `systemPrompt`, `tools`,
 * `allowedTools`, `skills` and `actorId` are never set, so the harness resource's own configuration
 * applies; the system prompt never contains question content.
 *
 * The event stream is folded by [HarnessStreamReducer]; assistant text is discarded, and collection stops
 * once the repair budget is exceeded.
 */
internal class HarnessAgentAdapter(
    private val client: BedrockAgentCoreClient,
    private val config: HarnessConfig,
    private val requestBuilder: AgentRequestBuilder = AgentRequestBuilder(config),
    private val budget: RepairBudgetConfig = RepairBudgetConfig(),
) : AgentPort {

    override suspend fun run(session: AgentSession, request: AgentRequest): AgentTranscript {
        val userMessage = requestBuilder.userMessage(request)
        val invoke = InvokeHarnessRequest {
            harnessArn = config.harnessArn
            qualifier = config.endpointName
            runtimeSessionId = session.runtimeSessionId
            maxIterations = config.maxIterations
            maxTokens = config.maxTokens
            timeoutSeconds = config.timeoutSeconds
            // Eval-only (P6): null in every normal deployment, so the harness resource's own model applies.
            config.modelOverride?.let { override ->
                model = HarnessModelConfiguration.BedrockModelConfig(
                    HarnessBedrockModelConfig {
                        modelId = override.modelId
                        apiFormat = HarnessBedrockApiFormat.fromValue(EvalModelOverride.API_FORMAT)
                        maxTokens = EvalModelOverride.MAX_TOKENS_PER_CALL
                        temperature = EvalModelOverride.TEMPERATURE
                    },
                )
            }
            messages = listOf(
                HarnessMessage {
                    role = HarnessConversationRole.User
                    content = listOf(HarnessContentBlock.Text(userMessage))
                },
            )
        }
        return client.invokeHarness(invoke) { response ->
            consume(response.stream)
        }
    }

    /** Folds a stream into a transcript. Internal so tests can feed canned events. */
    internal suspend fun consume(stream: Flow<InvokeHarnessStreamOutput>?): AgentTranscript {
        val reducer = HarnessStreamReducer(budget.maxAttempts)
        try {
            // Stops collecting at the first revalidate call beyond the budget (Req 5.5).
            stream?.firstOrNull { reducer.accept(it) == ReducerSignal.BudgetExceeded }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // validationException / internalServerException / runtimeClientError surface here. The type is
            // always logged. The message is logged only for the in-stream service error types below.
            val detail = serviceErrorDetail(error)
            logger.warn { "Harness stream ended with an error exceptionType=${error.javaClass.name}$detail" }
            reducer.streamFailed()
        }
        return reducer.transcript()
    }

    private companion object {
        const val MAX_SERVICE_MESSAGE_CHARS = 300
        val NOT_PLAIN_TEXT = Regex("[^A-Za-z0-9 .,:;()'_-]")

        /**
         * The service's own message, for [RuntimeClientError] and [InternalServerException] only.
         *
         * Why this is safe: these messages are generated by the service, not echoed from the request. F-002
         * confirmed it for `modelStreamErrorException` ("Model produced invalid sequence as part of
         * ToolUse."). `ValidationException` is deliberately excluded because its text can quote request
         * values. Anything else, including unknown exception types, logs the type only. The text is
         * reduced to plain characters (no quotes, braces or newlines) and truncated.
         */
        fun serviceErrorDetail(error: Exception): String {
            if (error !is RuntimeClientError && error !is InternalServerException) return ""
            val plain = error.message.orEmpty().replace(NOT_PLAIN_TEXT, " ").replace(Regex(" +"), " ").trim()
                .take(MAX_SERVICE_MESSAGE_CHARS)
            return if (plain.isEmpty()) "" else " serviceMessage=$plain"
        }
    }
}
