package nl.vintik.questiondoctor.domain.rule

/** Outcome of deterministic structural validation (Requirement 1). */
sealed interface StructuralValidation {
    data object Valid : StructuralValidation

    data class Invalid(val violations: List<StructuralViolation>) : StructuralValidation {
        init { require(violations.isNotEmpty()) { "Invalid must carry at least one violation" } }
    }
}

/**
 * One structural problem, with a stable [code] for testing/telemetry and a content-free,
 * human-readable [message]. Messages name the rule, counts, or option position; the
 * duplicate-id/text messages name the duplicated value.
 *
 * The [message] is returned to the caller in the result; the content-free logging boundary
 * (Req 8.7) is enforced by the logger, which emits only [code] values and counts, never the
 * [message] (which may name a duplicated option id or text).
 */
data class StructuralViolation(
    val code: Code,
    val message: String,
) {
    enum class Code {
        STEM_BLANK,                          // 1.2
        TOO_FEW_OPTIONS,                     // 1.3
        MULTIPLE_CHOICE_NOT_ONE_CORRECT,     // 1.4
        MULTIPLE_RESPONSE_UNDER_TWO_CORRECT, // 1.5
        OPTION_ID_BLANK,                     // 1.6
        DUPLICATE_OPTION_ID,                 // 1.7
        OPTION_TEXT_BLANK,                   // 1.8
        DUPLICATE_OPTION_TEXT,               // 1.9
    }
}
