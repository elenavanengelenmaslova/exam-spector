package nl.vintik.examspector.infra.aws.agenttools.tool

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.application.usecase.ReviewQuestionUseCase
import nl.vintik.examspector.domain.model.ExamContext
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewReport

/**
 * Tool input: the question and an optional [ExamContext] (inherited serializable types). Unknown keys,
 * such as caller-supplied model parameters, are dropped by decoding and never forwarded.
 */
@Serializable
data class ReviewQuestionInput(
    val stem: String,
    val options: List<QuestionOption>,
    val format: QuestionFormat,
    val examContext: ExamContext? = null,
)

/**
 * Either [report] (structurally valid, review ran) or [violations] (structurally rejected, no model
 * call). [reviewed] is true exactly when [report] is present. [digest] is the Question_Digest of this
 * call's own input (Req 2.2), so the Runner can tell a review of the original from a review of a proposal.
 */
@Serializable
data class ReviewQuestionOutput(
    val reviewed: Boolean,
    val digest: QuestionDigest,
    val report: ReviewReport? = null,
    val violations: List<StructuralViolationDto> = emptyList(),
)

/**
 * `review_question`: delegates to the inherited [ReviewQuestionUseCase] unchanged. The report is the
 * inherited serializable [ReviewReport], encoded with the shared null-omitting Json configuration.
 * Review content is returned to the caller but never logged.
 */
class ReviewQuestionHandler(
    private val reviewQuestion: ReviewQuestionUseCase,
) : ToolHandler<ReviewQuestionInput, ReviewQuestionOutput>(
    toolName = ToolName.REVIEW_QUESTION,
    input = ReviewQuestionInput.serializer(),
    output = ReviewQuestionOutput.serializer(),
) {
    override fun execute(args: ReviewQuestionInput): ToolResponse<ReviewQuestionOutput> {
        val question = QuestionUnderReview(
            stem = args.stem,
            options = args.options,
            format = args.format,
            examContext = args.examContext,
        )
        val digest = QuestionDigest.of(question)
        val output = when (val outcome = runBlocking { reviewQuestion.execute(question) }) {
            is ReviewOutcome.Reviewed -> ReviewQuestionOutput(reviewed = true, digest = digest, report = outcome.report)
            is ReviewOutcome.StructurallyRejected -> ReviewQuestionOutput(
                reviewed = false,
                digest = digest,
                violations = outcome.violations.map { StructuralViolationDto(it.code.name, it.message) },
            )
        }
        return ToolResponse.Succeeded(output)
    }
}
