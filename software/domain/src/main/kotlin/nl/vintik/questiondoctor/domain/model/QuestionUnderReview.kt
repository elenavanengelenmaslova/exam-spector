package nl.vintik.questiondoctor.domain.model

import kotlinx.serialization.Serializable

/**
 * The question submitted for review, plus the optional target-exam context.
 *
 * QuestionDoctor is stateless in Stage 1: this is the entire input, and nothing about it is persisted.
 */
@Serializable
data class QuestionUnderReview(
    val stem: String,
    val options: List<QuestionOption>,
    val format: QuestionFormat,
    val examContext: ExamContext? = null,
)

/** One answer option with its explanation and whether it is marked correct. */
@Serializable
data class QuestionOption(
    val id: String,
    val text: String,
    val isCorrect: Boolean,
    val explanation: String? = null,
)

/** Supported question formats. */
@Serializable
enum class QuestionFormat {
    /** Exactly one correct option. */
    MULTIPLE_CHOICE,

    /** Two or more correct options ("select N"). */
    MULTIPLE_RESPONSE,
}
