package nl.vintik.questiondoctor.infra.aws.review

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.questiondoctor.domain.model.EvidenceBasis
import nl.vintik.questiondoctor.domain.model.ReviewDimension
import nl.vintik.questiondoctor.domain.model.Verdict
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Property 13 (output half) for [OutputSchemaValidator.validate]: **the output size cap is enforced
 * before parsing** (see the design doc, section 5; Req 8.6).
 *
 * The cap check is the first thing the validator does: any `rawText` whose length exceeds the
 * configured `maxOutputChars` is rejected with [SchemaResult.Invalid] *regardless of whether the
 * content would otherwise be a perfectly valid [DimensionResponse]*. This test proves that by
 * straddling the boundary with content that is, under the cap, a fully valid response:
 *
 *  - **Over the cap** (length == cap + 1, and further overshoots): the validator must return
 *    [SchemaResult.Invalid] even though the same JSON under the cap validates — i.e. the cap, not the
 *    content, is the cause of rejection.
 *  - **At the cap** (length == cap, and shorter): the same otherwise-valid JSON must return
 *    [SchemaResult.Ok], confirming the boundary is inclusive (`length <= cap` accepted,
 *    `length == cap + 1` rejected) and that the cap is the only thing separating the two cases.
 *
 * ## Strategy
 *
 * A generator produces a minimal, otherwise-valid [DimensionResponse] JSON for a general dimension,
 * then pads it to an exact total length with trailing ASCII whitespace. Trailing whitespace keeps the
 * JSON parseable (the validator's `Json` is lenient) and leaves every schema field valid, so the only
 * reason the over-cap case can fail is the length check. The cap itself is varied across runs, and the
 * target length is chosen to straddle the boundary: lengths `> cap` must be rejected and lengths
 * `<= cap` (with the content complete) must be accepted. Bedrock is never called (see the
 * testing-and-evals steering).
 *
 * Validates: Requirements 8.6
 */
class OutputSizeCapPropertyTest {

    /** A general (non-difficulty) dimension whose otherwise-valid JSON needs no depthOfKnowledge. */
    private val dimension = ReviewDimension.FACTUAL_CORRECTNESS

    /**
     * An otherwise-valid response JSON for [dimension]: correct dimension name, an allowed general
     * verdict, a recognised evidence basis, a non-empty explanation, and no confidence (so there is no
     * honesty-invariant interaction). This string is the minimal valid content we pad around the cap.
     */
    private val validBody: String = buildString {
        append("{")
        append("\"dimension\":\"").append(dimension.name).append("\",")
        append("\"verdict\":\"").append(Verdict.PASS.name).append("\",")
        append("\"explanation\":\"ok\",")
        append("\"evidenceBasis\":\"").append(EvidenceBasis.MODEL_KNOWLEDGE.name).append("\"")
        append("}")
    }

    // --- (a) Over the cap: rejected even though the content is otherwise valid ---------------------

    @Property(tries = 200)
    fun `output longer than the cap is rejected even when otherwise valid`(
        @ForAll("overCapCases") case: CapCase,
    ) {
        val rawText = pad(validBody, case.length)
        require(rawText.length > case.cap) { "test setup: raw length ${rawText.length} must exceed cap ${case.cap}" }

        val validator = OutputSchemaValidator(maxOutputChars = case.cap)
        val result = validator.validate(dimension, rawText)

        assertInstanceOf(
            SchemaResult.Invalid::class.java,
            result,
            "rawText of length ${rawText.length} must be rejected under cap ${case.cap}, " +
                "even though the same content under the cap is valid",
        )
    }

    // --- (b) At or under the cap: the same valid content is accepted (cap is the only cause) -------

    @Property(tries = 200)
    fun `the same valid output at or under the cap is accepted`(
        @ForAll("underCapCases") case: CapCase,
    ) {
        val rawText = pad(validBody, case.length)
        require(rawText.length <= case.cap) { "test setup: raw length ${rawText.length} must not exceed cap ${case.cap}" }

        val validator = OutputSchemaValidator(maxOutputChars = case.cap)
        val result = validator.validate(dimension, rawText)

        assertInstanceOf(
            SchemaResult.Ok::class.java,
            result,
            "rawText of length ${rawText.length} (<= cap ${case.cap}) with otherwise-valid content " +
                "must be accepted, confirming only the size cap rejects the over-cap case",
        )
    }

    // --- (c) Exact boundary: length == cap accepted, length == cap + 1 rejected --------------------

    @Property(tries = 200)
    fun `the boundary is inclusive at the cap and exclusive one past it`(
        @ForAll("boundaryCaps") cap: Int,
    ) {
        val validator = OutputSchemaValidator(maxOutputChars = cap)

        val atCap = pad(validBody, cap)
        assertTrue(atCap.length == cap, "test setup: at-cap length must equal the cap")
        assertInstanceOf(
            SchemaResult.Ok::class.java,
            validator.validate(dimension, atCap),
            "length == cap ($cap) must be accepted",
        )

        val overBoundary = pad(validBody, cap + 1)
        assertTrue(overBoundary.length == cap + 1, "test setup: over-boundary length must equal cap + 1")
        assertInstanceOf(
            SchemaResult.Invalid::class.java,
            validator.validate(dimension, overBoundary),
            "length == cap + 1 (${cap + 1}) must be rejected",
        )
    }

    /**
     * Pad [body] with trailing spaces until the result has exactly [targetLength] characters. The
     * target is always >= the body length (the generators guarantee it), so no truncation happens and
     * the JSON content is preserved intact — only trailing whitespace is added, which the lenient
     * parser ignores.
     */
    private fun pad(body: String, targetLength: Int): String {
        require(targetLength >= body.length) {
            "test setup: target length $targetLength must be >= body length ${body.length}"
        }
        return body + " ".repeat(targetLength - body.length)
    }

    /** A (cap, target-length) pair for one straddling case. */
    data class CapCase(val cap: Int, val length: Int)

    /**
     * Over-cap cases: a cap at or above the valid body length, and a target length strictly greater
     * than the cap (from one past it up to a healthy overshoot). The body fits under the cap, so the
     * only reason the padded text can be rejected is its length.
     */
    @Provide
    fun overCapCases(): Arbitrary<CapCase> {
        val caps: Arbitrary<Int> = Arbitraries.integers().between(validBody.length, 5_000)
        return caps.flatMap { cap ->
            Arbitraries.integers().between(cap + 1, cap + 2_000).map { len -> CapCase(cap, len) }
        }
    }

    /**
     * Under/at-cap cases: a cap at or above the valid body length, and a target length between the
     * body length (inclusive) and the cap (inclusive), so the padded text stays a complete, valid
     * response within the limit.
     */
    @Provide
    fun underCapCases(): Arbitrary<CapCase> {
        val caps: Arbitrary<Int> = Arbitraries.integers().between(validBody.length, 5_000)
        return caps.flatMap { cap ->
            Arbitraries.integers().between(validBody.length, cap).map { len -> CapCase(cap, len) }
        }
    }

    /** Caps at or above the valid body length, used to probe the exact inclusive boundary. */
    @Provide
    fun boundaryCaps(): Arbitrary<Int> =
        Arbitraries.integers().between(validBody.length, 5_000)
}
