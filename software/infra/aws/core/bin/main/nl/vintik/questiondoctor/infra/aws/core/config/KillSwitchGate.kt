package nl.vintik.questiondoctor.infra.aws.core.config

/**
 * Single source of truth for the Stage-1 kill-switch semantics (Requirement 8).
 *
 * Values are read live from [Environment] on every call rather than captured once, so a SnapStart
 * restore observes the current environment rather than whatever was present at snapshot time.
 *
 * The two switches are deliberately asymmetric:
 * - `AI_REVIEW_ENABLED` fails *open*: absent or empty means review is enabled (R8.4). Only an explicit
 *   non-`"true"` value turns it off (R8.1).
 * - `EXPENSIVE_MODEL_ENABLED` fails *closed*: absent or empty means the premium model stays off (R8.5).
 *   Only the literal `"true"` enables it (R8.3).
 */
object KillSwitchGate {

    private const val ENABLED_VALUE = "true"

    /**
     * Whether Bedrock-backed AI review may run.
     *
     * `AI_REVIEW_ENABLED` absent or empty => enabled (R8.4); the literal `"true"` => enabled; any other
     * value => disabled (R8.1).
     */
    fun aiReviewEnabled(): Boolean =
        when (val raw = Environment.rawAiReviewEnabled) {
            null -> true
            else -> raw.isEmpty() || raw == ENABLED_VALUE
        }

    /**
     * Whether a premium/expensive model may be used.
     *
     * `EXPENSIVE_MODEL_ENABLED` absent or empty => disabled (R8.5); only the literal `"true"` => enabled
     * (R8.3).
     */
    fun expensiveModelEnabled(): Boolean =
        Environment.rawExpensiveModelEnabled == ENABLED_VALUE
}
