package nl.vintik.questiondoctor.domain.rule

import nl.vintik.questiondoctor.domain.model.QuestionFormat
import nl.vintik.questiondoctor.domain.model.QuestionUnderReview
import nl.vintik.questiondoctor.domain.rule.StructuralViolation.Code

/**
 * Deterministic, Bedrock-free structural validator (Requirement 1).
 *
 * Runs in Kotlin before any model call and reports **every** violated invariant, never
 * first-fail-only (Req 1.12). All string comparisons use trimmed values.
 */
object QuestionStructure {
    const val MIN_OPTIONS = 2

    private const val MULTIPLE_CHOICE_EXPECTED_CORRECT = 1
    private const val MULTIPLE_RESPONSE_MIN_CORRECT = 2

    fun validate(question: QuestionUnderReview): StructuralValidation {
        val violations = buildList {
            // Each check appends independently so all violations are collected (Req 1.12).

            // Stem blank after trim (1.2).
            if (question.stem.isBlank()) {
                add(StructuralViolation(Code.STEM_BLANK, "Stem must not be blank."))
            }

            // Fewer than two options (1.3).
            val optionCount = question.options.size
            if (optionCount < MIN_OPTIONS) {
                add(
                    StructuralViolation(
                        Code.TOO_FEW_OPTIONS,
                        "A question must have at least $MIN_OPTIONS options, but has $optionCount.",
                    ),
                )
            }

            // Format / correct-count rules (1.4, 1.5).
            val correctCount = question.options.count { it.isCorrect }
            when (question.format) {
                QuestionFormat.MULTIPLE_CHOICE ->
                    if (correctCount != MULTIPLE_CHOICE_EXPECTED_CORRECT) {
                        add(
                            StructuralViolation(
                                Code.MULTIPLE_CHOICE_NOT_ONE_CORRECT,
                                "MULTIPLE_CHOICE must have exactly " +
                                    "$MULTIPLE_CHOICE_EXPECTED_CORRECT correct option, " +
                                    "but has $correctCount.",
                            ),
                        )
                    }

                QuestionFormat.MULTIPLE_RESPONSE ->
                    if (correctCount < MULTIPLE_RESPONSE_MIN_CORRECT) {
                        add(
                            StructuralViolation(
                                Code.MULTIPLE_RESPONSE_UNDER_TWO_CORRECT,
                                "MULTIPLE_RESPONSE must have at least " +
                                    "$MULTIPLE_RESPONSE_MIN_CORRECT correct options, " +
                                    "but has $correctCount.",
                            ),
                        )
                    }
            }

            // Per-option id blank after trim, reporting position (1.6).
            question.options.forEachIndexed { index, option ->
                if (option.id.isBlank()) {
                    add(
                        StructuralViolation(
                            Code.OPTION_ID_BLANK,
                            "Option id at position ${index + 1} must not be blank.",
                        ),
                    )
                }
            }

            // Two or more ids equal after trim, naming the duplicate (1.7).
            duplicatesTrimmed(question.options.map { it.id }).forEach { duplicate ->
                add(
                    StructuralViolation(
                        Code.DUPLICATE_OPTION_ID,
                        "Duplicate option id: \"$duplicate\".",
                    ),
                )
            }

            // Per-option text blank after trim, reporting position (1.8).
            question.options.forEachIndexed { index, option ->
                if (option.text.isBlank()) {
                    add(
                        StructuralViolation(
                            Code.OPTION_TEXT_BLANK,
                            "Option text at position ${index + 1} must not be blank.",
                        ),
                    )
                }
            }

            // Two or more texts equal after trim, naming the duplicate (1.9).
            duplicatesTrimmed(question.options.map { it.text }).forEach { duplicate ->
                add(
                    StructuralViolation(
                        Code.DUPLICATE_OPTION_TEXT,
                        "Duplicate option text: \"$duplicate\".",
                    ),
                )
            }
        }

        return if (violations.isEmpty()) {
            StructuralValidation.Valid
        } else {
            StructuralValidation.Invalid(violations)
        }
    }

    /**
     * The distinct trimmed values that appear two or more times in [values], ignoring blanks (blanks
     * are reported by the dedicated blank checks). Preserves first-seen order of the duplicated value.
     */
    private fun duplicatesTrimmed(values: List<String>): List<String> =
        values.map { it.trim() }
            .filter { it.isNotEmpty() }
            .groupingBy { it }
            .eachCount()
            .filterValues { it >= MIN_OPTIONS }
            .keys
            .toList()
}
