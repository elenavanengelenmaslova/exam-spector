package nl.vintik.examspector.infra.aws.agentorchestrator

import aws.sdk.kotlin.services.bedrockagentcore.BedrockAgentCoreClient
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlock
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessMessage
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessConversationRole
import aws.sdk.kotlin.services.bedrockagentcore.model.InvokeHarnessRequest
import aws.sdk.kotlin.services.bedrockagentcore.model.InvokeHarnessStreamOutput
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
 * structured question JSON from [AgentRequestBuilder.userMessage]. `model`, `systemPrompt`, `tools`,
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
            // validationException / internalServerException / runtimeClientError surface here. Log the type
            // only: the message can quote request content.
            logger.warn { "Harness stream ended with an error exceptionType=${error.javaClass.name}" }
            reducer.streamFailed()
        }
        return reducer.transcript()
    }
}
