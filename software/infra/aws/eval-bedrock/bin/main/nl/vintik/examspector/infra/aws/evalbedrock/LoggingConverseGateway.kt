package nl.vintik.examspector.infra.aws.evalbedrock

import io.github.oshai.kotlinlogging.KotlinLogging

private val logger = KotlinLogging.logger {}

/**
 * Content-free logging for every eval model call. Logs the purpose tag, model id, outcome, token counts and
 * latency only: never the prompts, the model's text, or anything derived from the question under test.
 */
internal class LoggingConverseGateway(
    private val delegate: ConverseGateway,
    private val purpose: String,
) : ConverseGateway {

    override suspend fun converse(call: ConverseCall): ConverseOutcome {
        val outcome = delegate.converse(call)
        when (outcome) {
            is ConverseOutcome.Completed -> logger.info {
                "eval-bedrock call purpose=$purpose modelId=${call.modelId} outcome=completed " +
                    "inputTokens=${outcome.usage?.inputTokens} outputTokens=${outcome.usage?.outputTokens} " +
                    "latencyMs=${outcome.latencyMillis}"
            }
            is ConverseOutcome.Failed -> logger.warn {
                "eval-bedrock call purpose=$purpose modelId=${call.modelId} outcome=failed kind=${outcome.kind}"
            }
        }
        return outcome
    }
}
