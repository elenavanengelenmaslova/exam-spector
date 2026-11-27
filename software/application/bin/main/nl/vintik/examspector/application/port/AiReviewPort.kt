package nl.vintik.examspector.application.port

import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewDimension

/**
 * Port the application uses to run a single review dimension against an AI model.
 *
 * The infrastructure layer implements this over Amazon Bedrock with structured review prompts. The
 * application never knows about Bedrock, prompts, or Lambda. The server owns all AI parameters — the
 * caller never selects a model, token limits, or prompt.
 */
interface AiReviewPort {
    /**
     * Assess one [dimension] of the given [question]. Implementations must enforce the honesty rules
     * (label model judgments, prefer supplied guidelines, report uncertainty, never claim official
     * conformance without evidence) and, on insufficient basis or failure, return a safe
     * INSUFFICIENT_BASIS assessment rather than guessing.
     */
    suspend fun assess(dimension: ReviewDimension, question: QuestionUnderReview): Assessment
}
