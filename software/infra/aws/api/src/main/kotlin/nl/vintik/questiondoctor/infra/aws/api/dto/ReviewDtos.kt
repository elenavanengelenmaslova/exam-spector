package nl.vintik.questiondoctor.infra.aws.api.dto

import kotlinx.serialization.Serializable

/**
 * Public request body for `POST /v1/reviews`.
 *
 * This is the stable public contract, kept deliberately separate from the domain model so the domain
 * may evolve without breaking the API. Every scalar is nullable with a `null` default: an absent field
 * must surface as a *validation* failure with a field-naming message, not a `kotlinx.serialization`
 * parse failure that would lose the field name.
 *
 * [format] is a raw [String] rather than [QuestionFormatDto] so an unknown value becomes a 400 that
 * lists the permitted values (decoding straight into an enum would throw a generic parse error).
 */
@Serializable
data class ReviewRequest(
    val stem: String? = null,
    val options: List<AnswerOptionDto>? = null,
    val format: String? = null,
    val examContext: ExamContextDto? = null,
)

/** One answer option. Every scalar is nullable with a `null` default so absences are validation errors. */
@Serializable
data class AnswerOptionDto(
    val id: String? = null,
    val text: String? = null,
    val isCorrect: Boolean? = null,
    val explanation: String? = null,
)

/**
 * Optional target-exam context.
 *
 * All fields are nullable with `null` defaults. [targetDifficulty] is a raw [String] so an unknown
 * value becomes a 400 listing the permitted levels, rather than a generic parse error.
 */
@Serializable
data class ExamContextDto(
    val examName: String? = null,
    val examCode: String? = null,
    val targetDifficulty: String? = null,
    val objective: String? = null,
    val styleGuidelines: String? = null,
    val referenceMaterial: List<String>? = null,
)

/** API-facing question format. Mapped to the domain `QuestionFormat` by the request mapper. */
enum class QuestionFormatDto { SINGLE_ANSWER, MULTIPLE_ANSWER }

/** Consistent error envelope — exactly one field; never leak internal detail to callers. */
@Serializable
data class ErrorResponse(
    val error: String,
)
