package nl.vintik.questiondoctor.application.usecase

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import nl.vintik.questiondoctor.application.port.AiReviewPort
import nl.vintik.questiondoctor.domain.model.QuestionUnderReview
import nl.vintik.questiondoctor.domain.model.ReviewReport
import nl.vintik.questiondoctor.domain.rule.ApplicableDimensions
import nl.vintik.questiondoctor.domain.rule.QuestionStructure
import nl.vintik.questiondoctor.domain.rule.StructuralValidation

/**
 * Orchestrates a full review. Deterministic structural validation runs *first*, in Kotlin, before any
 * [AiReviewPort] (hence any Bedrock) call: a structurally invalid question short-circuits to
 * [ReviewOutcome.StructurallyRejected] with **zero** port calls (Req 1.1, 1.11, 1.12).
 *
 * When the question is structurally valid, the use case resolves the applicable dimensions for the
 * submission's exam context and runs each independently via [AiReviewPort], assembling a
 * [ReviewReport] wrapped in [ReviewOutcome.Reviewed].
 *
 * Dimensions are independent by design — each is assessed on its own and no verdict drives another.
 */
class ReviewQuestionUseCase(
    private val aiReview: AiReviewPort,
) {
    suspend fun execute(question: QuestionUnderReview): ReviewOutcome = coroutineScope {
        when (val structure = QuestionStructure.validate(question)) {
            // Structurally invalid: short-circuit before any port call (Req 1.1, 1.11, 1.12).
            is StructuralValidation.Invalid ->
                ReviewOutcome.StructurallyRejected(structure.violations)

            // Structurally valid: fan out over the applicable dimensions, each assessed independently.
            StructuralValidation.Valid -> {
                val dimensions = ApplicableDimensions.forContext(question.examContext)
                val assessments = dimensions
                    .map { dimension -> async { aiReview.assess(dimension, question) } }
                    .awaitAll()
                ReviewOutcome.Reviewed(ReviewReport(assessments = assessments))
            }
        }
    }
}
