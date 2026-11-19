package nl.vintik.questiondoctor.infra.aws.core.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Unit tests for [ReviewTuning.fromEnvironment] (review-engine task 5.2).
 *
 * These exercise the real parsing/default logic end-to-end: [ReviewTuning.fromEnvironment] delegates
 * to the `Environment.reviewXxx` getters, which read `System.getenv` and apply `toIntOrNull` /
 * `toFloatOrNull` with a documented default. We drive the behaviour by controlling the actual
 * process environment rather than mocking the getters away (mocking the getters would bypass the
 * very parsing/defaulting logic under test; mocking `System.getenv`, a JDK bootstrap class, is not
 * permitted on JVM 25). The real `Environment` getters and `ReviewTuning.fromEnvironment` therefore
 * run unchanged, so this covers the genuine parse / default / malformed-fallback behaviour.
 *
 * `System.getenv` has no portable setter, so [withEnvironment] temporarily installs values into the
 * JVM's cached process-environment map (via reflection, enabled by the test task's `--add-opens`
 * in this module's build) for the duration of a block and always restores the prior state in a
 * `finally`. JUnit/jqwik run these tests sequentially (no parallel executor is configured), so the
 * temporary mutation does not race other tests.
 *
 * Runs on every build with no Bedrock calls (see testing-and-evals steering).
 *
 * Validates: Requirements 8.1, 8.5, 8.6, 9.7
 */
class ReviewTuningTest {

    private val allReviewVars =
        listOf(
            "REVIEW_MAX_RETRIES",
            "REVIEW_TEMPERATURE",
            "REVIEW_MAX_TOKENS",
            "REVIEW_MAX_INPUT_CHARS",
            "REVIEW_MAX_OUTPUT_CHARS",
            "REVIEW_MAX_REFERENCE_ENTRIES",
        )

    @Test
    fun `absent env vars yield the documented defaults`() {
        // Clear every review var so each getter falls back to its documented default.
        withEnvironment(allReviewVars.associateWith { null }) {
            val tuning = ReviewTuning.fromEnvironment()

            assertEquals(1, tuning.maxRetries, "REVIEW_MAX_RETRIES default is 1")
            assertEquals(0.2f, tuning.temperature, "REVIEW_TEMPERATURE default is 0.2")
            assertEquals(1024, tuning.maxTokens, "REVIEW_MAX_TOKENS default is 1024")
            assertEquals(50_000, tuning.maxInputChars, "REVIEW_MAX_INPUT_CHARS default is 50000 (Req 8.5)")
            assertEquals(10_000, tuning.maxOutputChars, "REVIEW_MAX_OUTPUT_CHARS default is 10000 (Req 8.6)")
            assertEquals(20, tuning.maxReferenceEntries, "REVIEW_MAX_REFERENCE_ENTRIES default is 20")
        }
    }

    @Test
    fun `supplied values parse correctly for all six fields`() {
        val supplied =
            mapOf(
                "REVIEW_MAX_RETRIES" to "3",
                "REVIEW_TEMPERATURE" to "0.7",
                "REVIEW_MAX_TOKENS" to "2048",
                "REVIEW_MAX_INPUT_CHARS" to "12345",
                "REVIEW_MAX_OUTPUT_CHARS" to "6789",
                "REVIEW_MAX_REFERENCE_ENTRIES" to "42",
            )

        withEnvironment(supplied) {
            val tuning = ReviewTuning.fromEnvironment()

            assertEquals(3, tuning.maxRetries)
            assertEquals(0.7f, tuning.temperature)
            assertEquals(2048, tuning.maxTokens)
            assertEquals(12345, tuning.maxInputChars)
            assertEquals(6789, tuning.maxOutputChars)
            assertEquals(42, tuning.maxReferenceEntries)
        }
    }

    @Test
    fun `maxRetries of zero parses to zero for the fail-safe-on-first-failure path`() {
        // Req 9.7: 0 means fail safe on the first invalid response (no self-correction retry).
        // The parser must keep an explicit 0 as 0, never collapse it to the default of 1.
        withEnvironment(mapOf("REVIEW_MAX_RETRIES" to "0")) {
            val tuning = ReviewTuning.fromEnvironment()

            assertEquals(0, tuning.maxRetries, "explicit REVIEW_MAX_RETRIES=0 must parse to 0 (Req 9.7)")
        }
    }

    @Test
    fun `malformed values fall back to the documented defaults`() {
        val malformed =
            mapOf(
                "REVIEW_MAX_RETRIES" to "not-a-number",
                "REVIEW_TEMPERATURE" to "warm",
                "REVIEW_MAX_TOKENS" to "1_024",
                "REVIEW_MAX_INPUT_CHARS" to "",
                "REVIEW_MAX_OUTPUT_CHARS" to "10k",
                "REVIEW_MAX_REFERENCE_ENTRIES" to "twenty",
            )

        withEnvironment(malformed) {
            val tuning = ReviewTuning.fromEnvironment()

            assertEquals(1, tuning.maxRetries, "unparseable retries fall back to the default 1")
            assertEquals(0.2f, tuning.temperature, "unparseable temperature falls back to the default 0.2")
            assertEquals(1024, tuning.maxTokens, "unparseable tokens fall back to the default 1024")
            assertEquals(50_000, tuning.maxInputChars, "blank input cap falls back to the default 50000")
            assertEquals(10_000, tuning.maxOutputChars, "unparseable output cap falls back to the default 10000")
            assertEquals(20, tuning.maxReferenceEntries, "unparseable reference cap falls back to the default 20")
        }
    }

    /**
     * Runs [block] with the given environment overrides applied, then restores the prior state.
     *
     * A `null` value removes the variable (so a getter observes "absent"); a non-null value sets it.
     * Values seen through the block are read back by the real `Environment` getters via
     * `System.getenv`. The prior value of every touched key is captured first and restored in the
     * `finally`, so no state leaks to other tests.
     */
    private fun withEnvironment(overrides: Map<String, String?>, block: () -> Unit) {
        val env = ProcessEnvironmentHandle
        val previous: Map<String, String?> = overrides.keys.associateWith { System.getenv(it) }
        try {
            overrides.forEach { (key, value) -> env.set(key, value) }
            block()
        } finally {
            previous.forEach { (key, value) -> env.set(key, value) }
        }
    }

    /**
     * Mutates the JVM's cached process environment behind `System.getenv()`.
     *
     * `System.getenv()` reads an unmodifiable view over a private `theEnvironment` map in
     * `java.lang.ProcessEnvironment`, whose keys/values are the package-private `Variable`/`Value`
     * wrapper types (a plain `String` key is invisible to `getenv`). We therefore encode keys/values
     * through `Variable.valueOf` / `Value.valueOf` before mutating the map. Reflective access is
     * granted by the test task's `--add-opens=java.base/java.lang=ALL-UNNAMED` (see this module's
     * build.gradle.kts). Linux/macOS only, which matches the supported build/CI environments.
     */
    private object ProcessEnvironmentHandle {
        private val backing: MutableMap<Any, Any> = loadBackingMap()
        private val variableValueOf = factory("java.lang.ProcessEnvironment\$Variable")
        private val valueValueOf = factory("java.lang.ProcessEnvironment\$Value")

        /** Sets [name] to [value], or removes it entirely when [value] is `null` (observed as absent). */
        fun set(name: String, value: String?) {
            val key = variableValueOf(name)
            if (value == null) backing.remove(key) else backing[key] = valueValueOf(value)
        }

        @Suppress("UNCHECKED_CAST")
        private fun loadBackingMap(): MutableMap<Any, Any> {
            val field = Class.forName("java.lang.ProcessEnvironment").getDeclaredField("theEnvironment")
            field.isAccessible = true
            return field.get(null) as MutableMap<Any, Any>
        }

        private fun factory(className: String): (String) -> Any {
            val method = Class.forName(className).getDeclaredMethod("valueOf", String::class.java)
            method.isAccessible = true
            return { raw -> method.invoke(null, raw) }
        }
    }
}
