package nl.vintik.examspector.infra.aws.evalbedrock

import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.eval.prompt.ReviewModelPort
import nl.vintik.examspector.eval.prompt.ReviewRun
import nl.vintik.examspector.infra.aws.core.config.ReviewTuning
import nl.vintik.examspector.infra.aws.review.PromptBuilderService

/**
 * Focused review-prompt eval seam: renders the production prompt for one dimension, makes ONE Converse call
 * with the server-owned parameters and returns the raw text, so the eval applies the production schema check
 * itself. No self-correction retry here: the eval measures the prompt, not the retry loop.
 *
 * A failed call throws [EvalModelCallException] (kind only, no cause, no content). The runner records the
 * failure as a failed run, never as a pass.
 */
internal class ConverseReviewModelPort(
    private val gateway: ConverseGateway,
    private val modelId: String,
    private val tuning: ReviewTuning,
    private val promptBuilder: PromptBuilderService = PromptBuilderService(tuning.maxReferenceEntries),
) : ReviewModelPort {

    override suspend fun assess(dimension: ReviewDimension, question: QuestionUnderReview): ReviewRun {
        val rendered = promptBuilder.render(dimension, question)
        val call = ConverseCall(modelId, rendered.system, rendered.user, tuning.maxTokens, tuning.temperature)
        return when (val outcome = gateway.converse(call)) {
            is ConverseOutcome.Completed -> ReviewRun(outcome.text, outcome.usage, outcome.latencyMillis)
            is ConverseOutcome.Failed -> throw EvalModelCallException(outcome.kind.name)
        }
    }
}
