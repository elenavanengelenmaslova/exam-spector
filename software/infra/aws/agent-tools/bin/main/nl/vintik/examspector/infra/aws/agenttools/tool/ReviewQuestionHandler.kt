package nl.vintik.examspector.infra.aws.agenttools.tool

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.OriginalQuestionPort
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.application.usecase.ReviewQuestionUseCase
import nl.vintik.examspector.domain.model.ReviewReport

/**
 * Tool input: the inspection id only. The question under review is the stored, immutable original, so the
 * agent cannot substitute an edited copy (F-006). Unknown keys, such as a question payload or
 * caller-supplied model parameters, are dropped by decoding and never forwarded.
 */
@Serializable
data class ReviewQuestionInput(
    val inspectionId: String,
)

/**
 * Either [report] (structurally valid, review ran) or [violations] (structurally rejected, no model
 * call). [reviewed] is true exactly when [report] is present. [digest] is the Question_Digest of the
 * question actually reviewed (Req 2.2), so the Runner can tell a review of the original from a review of a proposal.
 */
@Serializable
data class ReviewQuestionOutput(
    val reviewed: Boolean,
    val digest: QuestionDigest,
    val report: ReviewReport? = null,
    val violations: List<StructuralViolationDto> = emptyList(),
)

/**
 * `review_question`: loads the stored original of the given inspection through [OriginalQuestionPort]
 * (one exact-key read) and delegates to the inherited [ReviewQuestionUseCase] unchanged. A malformed id is
 * rejected before any store access; a missing inspection is the same fixed `NOT_FOUND` the fetch tool returns.
 * Review content is returned to the caller but never logged.
 */
class ReviewQuestionHandler(
    private val reviewQuestion: ReviewQuestionUseCase,
    private val originals: OriginalQuestionPort,
) : ToolHandler<ReviewQuestionInput, ReviewQuestionOutput>(
    toolName = ToolName.REVIEW_QUESTION,
    input = ReviewQuestionInput.serializer(),
    output = ReviewQuestionOutput.serializer(),
) {
    override fun execute(args: ReviewQuestionInput): ToolResponse<ReviewQuestionOutput> {
        if (!FetchReferenceChunkHandler.INSPECTION_ID_FORMAT.matches(args.inspectionId)) {
            return ToolResponse.failed(FailureReason.INVALID_ARGUMENTS)
        }
        val question = runBlocking { originals.original(InspectionId(args.inspectionId)) }
            ?: return ToolResponse.failed(FailureReason.NOT_FOUND)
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
