package nl.vintik.questiondoctor.infra.aws.api.mapping

import nl.vintik.questiondoctor.domain.model.DifficultyLevel
import nl.vintik.questiondoctor.domain.model.ExamContext
import nl.vintik.questiondoctor.domain.model.QuestionFormat
import nl.vintik.questiondoctor.domain.model.QuestionOption
import nl.vintik.questiondoctor.domain.model.QuestionUnderReview
import nl.vintik.questiondoctor.infra.aws.api.dto.ExamContextDto
import nl.vintik.questiondoctor.infra.aws.api.dto.QuestionFormatDto
import nl.vintik.questiondoctor.infra.aws.api.validation.ValidatedReviewRequest

/**
 * Pure mapping from a *validated* request onto the domain [QuestionUnderReview].
 *
 * The mapper runs only after [nl.vintik.questiondoctor.infra.aws.api.validation.ReviewRequestValidator]
 * has succeeded, so it can assume well-formed input: non-blank stem, present option ids/texts and
 * correctness flags, and in-bounds exam-context fields. It trims every string field and reconciles the
 * API-facing [QuestionFormatDto] to the domain [QuestionFormat]. It performs no I/O and makes no
 * AI-parameter decisions, which keeps the mapping correctness properties testable without Bedrock.
 */
object RequestMapper {

    /** Maps a validated request to the domain model, using the enums already resolved by the validator. */
    fun toDomain(request: ValidatedReviewRequest): QuestionUnderReview {
        val original = request.original
        return QuestionUnderReview(
            stem = original.stem.orEmpty().trim(),
            options = original.options.orEmpty().map { option ->
                QuestionOption(
                    id = option.id.orEmpty().trim(),
                    text = option.text.orEmpty().trim(),
                    isCorrect = option.isCorrect == true,
                    explanation = option.explanation?.trim()?.ifBlank { null },
                )
            },
            format = toDomainFormat(request.format),
            examContext = toExamContext(original.examContext, request.targetDifficulty),
        )
    }

    /** Reconciles the API-facing format onto the domain format. */
    internal fun toDomainFormat(format: QuestionFormatDto): QuestionFormat =
        when (format) {
            QuestionFormatDto.SINGLE_ANSWER -> QuestionFormat.MULTIPLE_CHOICE
            QuestionFormatDto.MULTIPLE_ANSWER -> QuestionFormat.MULTIPLE_RESPONSE
        }

    /**
     * Maps the optional exam context. A wholly-absent context, or one whose fields are all absent, maps
     * to `null` so the use case treats it as "no context". Otherwise each present field is trimmed and
     * mapped, with [targetDifficulty] supplied as the enum already resolved by the validator.
     */
    internal fun toExamContext(
        dto: ExamContextDto?,
        targetDifficulty: DifficultyLevel?,
    ): ExamContext? {
        if (dto == null) return null

        val examName = dto.examName?.trim()?.ifBlank { null }
        val examCode = dto.examCode?.trim()?.ifBlank { null }
        val objective = dto.objective?.trim()?.ifBlank { null }
        val styleGuidelines = dto.styleGuidelines?.trim()?.ifBlank { null }
        val referenceMaterial = dto.referenceMaterial.orEmpty().map { it.trim() }

        val allAbsent = examName == null &&
            examCode == null &&
            targetDifficulty == null &&
            objective == null &&
            styleGuidelines == null &&
            referenceMaterial.isEmpty()
        if (allAbsent) return null

        return ExamContext(
            examName = examName,
            examCode = examCode,
            targetDifficulty = targetDifficulty,
            objective = objective,
            styleGuidelines = styleGuidelines,
            referenceMaterial = referenceMaterial,
        )
    }
}
