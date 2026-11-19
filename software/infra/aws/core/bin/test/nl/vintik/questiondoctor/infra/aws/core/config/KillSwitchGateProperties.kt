package nl.vintik.questiondoctor.infra.aws.core.config

import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Property tests for [KillSwitchGate] (design properties 10 and 12).
 *
 * The gate reads the raw switch values live from [Environment], which reads `System.getenv`. Process
 * environment variables cannot be set deterministically (or thread-safely) from a JVM test, so the
 * seam we control instead is the [Environment] object itself: `mockkObject(Environment)` lets us stub
 * `rawAiReviewEnabled` / `rawExpensiveModelEnabled` with exact values per iteration, with no reliance
 * on real env vars and therefore no flakiness. The mock is installed and torn down inside each
 * iteration so no state leaks between runs.
 *
 * Runs on every build with no Bedrock calls (see testing-and-evals steering).
 */
class KillSwitchGateProperties {

    /**
     * Property 10: The kill switch disables review for any non-true value.
     *
     * For any `AI_REVIEW_ENABLED` value that is neither absent, empty, nor the literal `"true"`,
     * `aiReviewEnabled()` is false; and when the value is absent, empty, or `"true"`, review is enabled.
     *
     * Validates: Requirements 8.1, 8.4
     */
    @Property(tries = 200)
    fun `AI review is disabled for any value that is not absent, empty, or the literal true`(
        @ForAll("nonTrueNonEmptyStrings") raw: String,
    ) {
        mockkObject(Environment)
        try {
            every { Environment.rawAiReviewEnabled } returns raw
            assertFalse(
                KillSwitchGate.aiReviewEnabled(),
                "AI_REVIEW_ENABLED=<$raw> is neither absent, empty, nor \"true\" so review must be disabled",
            )
        } finally {
            unmockkObject(Environment)
        }
    }

    /**
     * Property 10 (enabling half): absent, empty, or the literal `"true"` enables review.
     *
     * Validates: Requirements 8.1, 8.4
     */
    @Property(tries = 200)
    fun `AI review is enabled when the switch is absent, empty, or the literal true`(
        @ForAll("enablingAiValues") raw: String?,
    ) {
        mockkObject(Environment)
        try {
            every { Environment.rawAiReviewEnabled } returns raw
            assertTrue(
                KillSwitchGate.aiReviewEnabled(),
                "AI_REVIEW_ENABLED=<$raw> is absent, empty, or \"true\" so review must be enabled",
            )
        } finally {
            unmockkObject(Environment)
        }
    }

    /**
     * Property 12: The expensive-model gate is off unless explicitly true.
     *
     * For any `EXPENSIVE_MODEL_ENABLED` value other than the literal `"true"` (including absent and
     * empty), `expensiveModelEnabled()` is false.
     *
     * Validates: Requirements 8.3, 8.5
     */
    @Property(tries = 200)
    fun `the expensive-model gate is off for any value other than the literal true`(
        @ForAll("nonTrueExpensiveValues") raw: String?,
    ) {
        mockkObject(Environment)
        try {
            every { Environment.rawExpensiveModelEnabled } returns raw
            assertFalse(
                KillSwitchGate.expensiveModelEnabled(),
                "EXPENSIVE_MODEL_ENABLED=<$raw> is not the literal \"true\" so the premium model must stay off",
            )
        } finally {
            unmockkObject(Environment)
        }
    }

    /**
     * Property 12 (enabling half): only the literal `"true"` enables the premium model.
     *
     * Validates: Requirements 8.3, 8.5
     */
    @Property(tries = 1)
    fun `the expensive-model gate is on only for the literal true`() {
        mockkObject(Environment)
        try {
            every { Environment.rawExpensiveModelEnabled } returns "true"
            assertTrue(
                KillSwitchGate.expensiveModelEnabled(),
                "EXPENSIVE_MODEL_ENABLED=\"true\" must enable the premium model",
            )
        } finally {
            unmockkObject(Environment)
        }
    }

    /** Non-empty strings that are not the literal `"true"` — i.e. values that must disable AI review. */
    @Provide
    fun nonTrueNonEmptyStrings(): Arbitrary<String> =
        Arbitraries.strings().ofMinLength(1).ofMaxLength(50).filter { it != "true" }

    /** Values that must enable AI review: absent (null), empty, or the literal `"true"`. */
    @Provide
    fun enablingAiValues(): Arbitrary<String?> =
        Arbitraries.of(null, "", "true")

    /**
     * Values that must keep the expensive-model gate off: absent (null), empty, or any non-empty
     * string other than the literal `"true"`.
     */
    @Provide
    fun nonTrueExpensiveValues(): Arbitrary<String?> {
        val others: Arbitrary<String?> =
            Arbitraries.strings().ofMinLength(1).ofMaxLength(50).filter { it != "true" }.map { it as String? }
        val absentOrEmpty: Arbitrary<String?> = Arbitraries.of(null, "")
        return Arbitraries.oneOf(absentOrEmpty, others)
    }
}
