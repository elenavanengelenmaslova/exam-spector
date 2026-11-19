package nl.vintik.questiondoctor.infra.aws.review

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.questiondoctor.domain.model.Assessment
import nl.vintik.questiondoctor.domain.model.DepthOfKnowledge
import nl.vintik.questiondoctor.domain.model.EvidenceBasis
import nl.vintik.questiondoctor.domain.model.ReviewDimension
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Property 7 for [OutputSchemaValidator.validate]: **INSUFFICIENT_BASIS is never high-confidence.**
 *
 * The honesty invariant (see product steering): an assessment whose `evidenceBasis` is
 * `INSUFFICIENT_BASIS` must not carry high confidence. [OutputSchemaValidator] enforces this **before**
 * constructing the domain [Assessment], so a dishonest model response is rejected as
 * [SchemaResult.Invalid] and fed into bounded self-correction — it never surfaces as an uncaught
 * `IllegalArgumentException` from [Assessment]'s `init` (Req 7.6).
 *
 * `HIGH_CONFIDENCE` is `0.5`. The validator is strict on the boundary: it rejects
 * `confidence >= 0.5` for `INSUFFICIENT_BASIS` (so `0.5` itself is rejected, slightly stricter than
 * `Assessment.init`, which throws only when `confidence > 0.5`). Either way the validator returns
 * `Invalid` for the whole `[0.5, 1.0]` range, which is what this property asserts.
 *
 * ## Strategy
 *
 * Every raw response string is a well-formed [DimensionResponse] JSON produced with
 * `kotlinx.serialization`, so JSON parsing, the dimension match, the verdict set, the explanation,
 * and (for difficulty) `depthOfKnowledge` are all satisfied — the response is valid in **every** way
 * except the confidence/evidence-basis combination under test. That isolation is what makes the
 * assertion attributable to the honesty guard alone.
 *
 * Two complementary sub-properties confirm the guard rejects **only** the dishonest combination:
 *  - a dishonest response (`INSUFFICIENT_BASIS` + confidence in `[0.5, 1.0]`) is always `Invalid`;
 *  - an honest response (`INSUFFICIENT_BASIS` + confidence in `[0.0, 0.5)` or null) is always `Ok`,
 *    and the mapped [Assessment] preserves the low/empty confidence.
 *
 * No Bedrock is called — the validator operates purely on the raw text (see testing-and-evals
 * steering). The `maxOutputChars` cap is set high enough that no generated string trips the size cap,
 * keeping the confidence guard the only decisive rule.
 *
 * Validates: Requirements 7.6, 3.7, 5.5, 9.3
 */
class InsufficientBasisConfidenceGuardPropertyTest {

    private val validator = OutputSchemaValidator(maxOutputChars = MAX_OUTPUT_CHARS)

    /**
     * Main property: an otherwise-valid response with `evidenceBasis = INSUFFICIENT_BASIS` and
     * `confidence` in `[0.5, 1.0]` is rejected before [Assessment] construction, so `validate` returns
     * [SchemaResult.Invalid] and never throws.
     */
    @Property(tries = 200)
    fun `INSUFFICIENT_BASIS with high confidence is rejected before Assessment construction`(
        @ForAll("highConfidenceCases") case: Case,
    ) {
        val result = validator.validate(case.dimension, case.rawJson)

        assertInstanceOf(
            SchemaResult.Invalid::class.java,
            result,
            "INSUFFICIENT_BASIS with confidence ${case.confidence} (>= ${Assessment.HIGH_CONFIDENCE}) " +
                "must be rejected, raw=${case.rawJson}",
        )
    }

    /**
     * Complementary property: the guard rejects **only** the dishonest combination — an otherwise-valid
     * `INSUFFICIENT_BASIS` response whose `confidence` is below `HIGH_CONFIDENCE` (or null) is accepted
     * as [SchemaResult.Ok], and the mapped [Assessment] carries that honest confidence.
     */
    @Property(tries = 200)
    fun `INSUFFICIENT_BASIS with honest low or absent confidence is accepted`(
        @ForAll("honestConfidenceCases") case: Case,
    ) {
        val result = validator.validate(case.dimension, case.rawJson)

        val ok = assertInstanceOf(
            SchemaResult.Ok::class.java,
            result,
            "INSUFFICIENT_BASIS with confidence ${case.confidence} (< ${Assessment.HIGH_CONFIDENCE}) " +
                "and all other fields valid must be accepted, raw=${case.rawJson}",
        )
        assertEquals(
            EvidenceBasis.INSUFFICIENT_BASIS,
            ok.assessment.evidenceBasis,
            "the mapped assessment must keep the INSUFFICIENT_BASIS evidence basis",
        )
        assertEquals(
            case.confidence,
            ok.assessment.confidence,
            "the mapped assessment must preserve the honest confidence",
        )
        assertTrue(
            ok.assessment.confidence == null || ok.assessment.confidence!! < Assessment.HIGH_CONFIDENCE,
            "an accepted INSUFFICIENT_BASIS assessment must have null or sub-0.5 confidence",
        )
    }

    /** One generated scenario: a dimension plus the JSON the model is pretending to have emitted. */
    data class Case(val dimension: ReviewDimension, val confidence: Double?, val rawJson: String)

    /** `INSUFFICIENT_BASIS` with `confidence` in `[0.5, 1.0]` — the dishonest combination. */
    @Provide
    fun highConfidenceCases(): Arbitrary<Case> =
        cases(confidences = Arbitraries.doubles().between(Assessment.HIGH_CONFIDENCE, 1.0))

    /**
     * `INSUFFICIENT_BASIS` with an honest confidence: either absent (null) or in `[0.0, 0.5)`.
     * `0.5` is excluded via an exclusive upper bound so the boundary stays on the dishonest side.
     */
    @Provide
    fun honestConfidenceCases(): Arbitrary<Case> {
        val lowConfidences: Arbitrary<Double?> =
            Arbitraries.doubles().between(0.0, true, Assessment.HIGH_CONFIDENCE, false).map { it }
        val absent: Arbitrary<Double?> = Arbitraries.just(null)
        return casesNullable(confidences = Arbitraries.oneOf(lowConfidences, absent))
    }

    /** Non-null confidence cases. */
    private fun cases(confidences: Arbitrary<Double>): Arbitrary<Case> =
        casesNullable(confidences.map { it as Double? })

    /**
     * Builds cases across all dimensions. For `DIFFICULTY_APPROPRIATENESS` a valid `depthOfKnowledge`
     * is supplied and a difficulty verdict chosen; every other dimension omits `depthOfKnowledge` and
     * chooses a general verdict. Only `evidenceBasis = INSUFFICIENT_BASIS` is used, since that is the
     * basis the honesty guard applies to.
     */
    private fun casesNullable(confidences: Arbitrary<Double?>): Arbitrary<Case> {
        val dimensions = Arbitraries.of(*ReviewDimension.entries.toTypedArray())
        return Combinators.combine(dimensions, confidences, explanations())
            .`as` { dimension, confidence, explanation ->
                val isDifficulty = dimension == ReviewDimension.DIFFICULTY_APPROPRIATENESS
                val verdict = if (isDifficulty) "APPROPRIATE" else "PASS"
                val depth = if (isDifficulty) DepthOfKnowledge.UNDERSTANDING.name else null
                val response = DimensionResponse(
                    dimension = dimension.name,
                    verdict = verdict,
                    explanation = explanation,
                    suggestions = emptyList(),
                    evidenceBasis = EvidenceBasis.INSUFFICIENT_BASIS.name,
                    confidence = confidence,
                    depthOfKnowledge = depth,
                )
                Case(dimension, confidence, json.encodeToString(response))
            }
    }

    /** Non-blank explanations, so the explanation rule is always satisfied. */
    private fun explanations(): Arbitrary<String> =
        Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(80)

    companion object {
        /** Comfortably above any serialized case, so the output size cap is never the decisive rule. */
        private const val MAX_OUTPUT_CHARS = 10_000

        /** Encodes nulls explicitly so an absent confidence round-trips as `"confidence": null`. */
        private val json = Json { encodeDefaults = true }
    }
}
