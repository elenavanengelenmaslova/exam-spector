package nl.vintik.questiondoctor.infra.aws.api.validation

import nl.vintik.questiondoctor.domain.model.DifficultyLevel
import nl.vintik.questiondoctor.infra.aws.api.dto.AnswerOptionDto
import nl.vintik.questiondoctor.infra.aws.api.dto.ExamContextDto
import nl.vintik.questiondoctor.infra.aws.api.dto.QuestionFormatDto
import nl.vintik.questiondoctor.infra.aws.api.dto.ReviewRequest

/**
 * Outcome of server-side structural validation of a [ReviewRequest].
 *
 * The validator never throws on user input (a malformed request is not a bug): it returns a typed
 * result so the handler owns the HTTP mapping. A [Valid] result carries the parsed [QuestionFormatDto]
 * and the resolved [DifficultyLevel] so the mapper does not re-parse the raw enum strings.
 */
sealed interface ValidationResult {
    /** The request is structurally sound. [request] carries the already-parsed enums for the mapper. */
    data class Valid(val request: ValidatedReviewRequest) : ValidationResult

    /**
     * The request failed validation. [message] names the offending field or rule and never contains
     * payload content, except an offending option identifier (which R4.5 requires surfacing).
     */
    data class Invalid(val message: String) : ValidationResult
}

/**
 * A [ReviewRequest] that has passed validation, with the enum fields already resolved.
 *
 * [original] is the untrimmed request as received; the mapper trims the string fields itself. [format]
 * and [targetDifficulty] are the parsed enum values so neither the handler nor the mapper re-parses
 * the raw strings. [targetDifficulty] is `null` when no exam context or no target difficulty was
 * supplied.
 */
data class ValidatedReviewRequest(
    val original: ReviewRequest,
    val format: QuestionFormatDto,
    val targetDifficulty: DifficultyLevel?,
)

/**
 * Pure, first-failure-wins structural validation for a [ReviewRequest].
 *
 * All server-side structural checks run here, before the review use case is invoked. The check order
 * is deterministic so error messages are stable, but only the *first* failure is reported. On success
 * the parsed [QuestionFormatDto] and [DifficultyLevel] are returned so downstream code need not
 * re-parse them.
 */
object ReviewRequestValidator {

    private const val STEM_MAX = 4000
    private const val OPTIONS_MIN = 2
    private const val OPTIONS_MAX = 10
    private const val OPTION_ID_MAX = 64
    private const val OPTION_TEXT_MAX = 2000
    private const val EXPLANATION_MAX = 2000
    private const val EXAM_NAME_MAX = 200
    private const val EXAM_CODE_MAX = 50
    private const val OBJECTIVE_MAX = 2000
    private const val STYLE_GUIDELINES_MAX = 10000
    private const val REFERENCE_MATERIAL_MAX_ENTRIES = 20
    private const val REFERENCE_MATERIAL_ENTRY_MAX = 20000

    private val FORMAT_VALUES = QuestionFormatDto.entries.joinToString(", ") { it.name }
    private val DIFFICULTY_VALUES = DifficultyLevel.entries.joinToString(", ") { it.name }

    fun validate(request: ReviewRequest): ValidationResult {
        val format = parseFormat(request.format) ?: return invalidFormat()

        validateStem(request.stem)?.let { return it }

        val options = request.options
        if (options == null || options.size !in OPTIONS_MIN..OPTIONS_MAX) {
            return ValidationResult.Invalid(
                "A question must have between $OPTIONS_MIN and $OPTIONS_MAX answer options.",
            )
        }

        validateOptions(options)?.let { return it }
        validateCorrectCount(format, options)?.let { return it }

        val difficulty = when (val contextResult = validateExamContext(request.examContext)) {
            is ExamContextResult.Invalid -> return ValidationResult.Invalid(contextResult.message)
            is ExamContextResult.Ok -> contextResult.targetDifficulty
        }

        return ValidationResult.Valid(ValidatedReviewRequest(request, format, difficulty))
    }

    private fun parseFormat(raw: String?): QuestionFormatDto? =
        QuestionFormatDto.entries.firstOrNull { it.name == raw }

    private fun invalidFormat(): ValidationResult.Invalid =
        ValidationResult.Invalid("Question format is required and must be one of: $FORMAT_VALUES.")

    private fun validateStem(stem: String?): ValidationResult.Invalid? {
        val trimmed = stem?.trim()
        if (trimmed.isNullOrEmpty()) {
            return ValidationResult.Invalid("Question stem is required and must not be blank.")
        }
        if (trimmed.length > STEM_MAX) {
            return ValidationResult.Invalid("Question stem must be at most $STEM_MAX characters.")
        }
        return null
    }

    private fun validateOptions(options: List<AnswerOptionDto>): ValidationResult.Invalid? {
        val seenIds = mutableSetOf<String>()
        options.forEachIndexed { index, option ->
            val trimmedId = option.id?.trim()
            if (trimmedId.isNullOrEmpty()) {
                return ValidationResult.Invalid("Answer option at index $index has a blank identifier.")
            }
            if (trimmedId.length > OPTION_ID_MAX) {
                return ValidationResult.Invalid(
                    "Answer option at index $index has an identifier longer than $OPTION_ID_MAX characters.",
                )
            }
            if (!seenIds.add(trimmedId)) {
                return ValidationResult.Invalid("Duplicate answer option identifier: '$trimmedId'.")
            }

            val trimmedText = option.text?.trim()
            if (trimmedText.isNullOrEmpty() || trimmedText.length > OPTION_TEXT_MAX) {
                return ValidationResult.Invalid(
                    "Answer option at index $index must have text between 1 and $OPTION_TEXT_MAX characters.",
                )
            }

            val explanation = option.explanation
            if (explanation != null) {
                val trimmedExplanation = explanation.trim()
                if (trimmedExplanation.isEmpty() || trimmedExplanation.length > EXPLANATION_MAX) {
                    return ValidationResult.Invalid(
                        "Answer option at index $index has an explanation that must be between 1 and " +
                            "$EXPLANATION_MAX characters when present.",
                    )
                }
            }

            if (option.isCorrect == null) {
                return ValidationResult.Invalid(
                    "Answer option at index $index must declare a boolean correctness flag.",
                )
            }
        }
        return null
    }

    private fun validateCorrectCount(
        format: QuestionFormatDto,
        options: List<AnswerOptionDto>,
    ): ValidationResult.Invalid? {
        val correctCount = options.count { it.isCorrect == true }
        return when (format) {
            QuestionFormatDto.SINGLE_ANSWER ->
                if (correctCount != 1) {
                    ValidationResult.Invalid("SINGLE_ANSWER questions require exactly one correct option.")
                } else {
                    null
                }

            QuestionFormatDto.MULTIPLE_ANSWER ->
                if (correctCount !in 2..3) {
                    ValidationResult.Invalid(
                        "MULTIPLE_ANSWER questions require between two and three correct options.",
                    )
                } else {
                    null
                }
        }
    }

    private sealed interface ExamContextResult {
        data class Ok(val targetDifficulty: DifficultyLevel?) : ExamContextResult
        data class Invalid(val message: String) : ExamContextResult
    }

    private fun validateExamContext(context: ExamContextDto?): ExamContextResult {
        if (context == null) return ExamContextResult.Ok(null)

        boundedFieldError("Exam name", context.examName, EXAM_NAME_MAX)?.let {
            return ExamContextResult.Invalid(it)
        }
        boundedFieldError("Exam code", context.examCode, EXAM_CODE_MAX)?.let {
            return ExamContextResult.Invalid(it)
        }
        boundedFieldError("Objective", context.objective, OBJECTIVE_MAX)?.let {
            return ExamContextResult.Invalid(it)
        }
        boundedFieldError("Style guidelines", context.styleGuidelines, STYLE_GUIDELINES_MAX)?.let {
            return ExamContextResult.Invalid(it)
        }

        validateReferenceMaterial(context.referenceMaterial)?.let {
            return ExamContextResult.Invalid(it)
        }

        val difficulty = context.targetDifficulty?.let { raw ->
            parseDifficulty(raw) ?: return ExamContextResult.Invalid(
                "Target difficulty must be one of: $DIFFICULTY_VALUES.",
            )
        }

        return ExamContextResult.Ok(difficulty)
    }

    /** Validates an optional bounded string field. A `null` field is omitted and always valid. */
    private fun boundedFieldError(fieldName: String, value: String?, max: Int): String? {
        if (value == null) return null
        val trimmed = value.trim()
        if (trimmed.isEmpty() || trimmed.length > max) {
            return "$fieldName must be between 1 and $max characters."
        }
        return null
    }

    private fun validateReferenceMaterial(entries: List<String>?): String? {
        if (entries == null) return null
        if (entries.size > REFERENCE_MATERIAL_MAX_ENTRIES) {
            return "Reference material must contain at most $REFERENCE_MATERIAL_MAX_ENTRIES entries."
        }
        entries.forEachIndexed { index, entry ->
            val trimmed = entry.trim()
            if (trimmed.isEmpty() || trimmed.length > REFERENCE_MATERIAL_ENTRY_MAX) {
                return "Reference material entry at index $index must be between 1 and " +
                    "$REFERENCE_MATERIAL_ENTRY_MAX characters."
            }
        }
        return null
    }

    private fun parseDifficulty(raw: String): DifficultyLevel? =
        DifficultyLevel.entries.firstOrNull { it.name == raw }
}
