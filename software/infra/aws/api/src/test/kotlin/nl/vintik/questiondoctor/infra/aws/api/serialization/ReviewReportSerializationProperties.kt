package nl.vintik.questiondoctor.infra.aws.api.serialization

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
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
import nl.vintik.questiondoctor.domain.model.ReviewReport
import nl.vintik.questiondoctor.domain.model.Suggestion
import nl.vintik.questiondoctor.domain.model.Verdict
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Property tests for `ReviewReport` response serialization through the shared [reviewJson]
 * (`explicitNulls = false`) configuration (design Properties 8 and 9).
 *
 * Feature: submit-question-for-review.
 *
 * - Property 8: ReviewReport serialization round-trips. For any [ReviewReport] (any list of
 *   [Assessment]s with valid confidence / depth-of-knowledge), serializing it to JSON and
 *   deserializing it back yields an equal [ReviewReport], with every assessment's dimension, verdict,
 *   explanation, suggestions, and evidence basis preserved.
 * - Property 9: Absent optional assessment fields are omitted, not null. For any [Assessment] whose
 *   `confidence` or `depthOfKnowledge` is null, the serialized JSON contains no key for the null
 *   field; and where present, the corresponding keys appear.
 *
 * Both properties exercise the exact shared [reviewJson] instance the handler uses (via
 * [encodeReviewReport] for round-trip, and [reviewJson] directly for key inspection), so what is
 * verified is the real response-encoding behaviour, not a bespoke configuration.
 *
 * The generators only ever produce **valid** [Assessment]s: `confidence`, when present, is within
 * `0.0..1.0`, and an `INSUFFICIENT_BASIS` assessment never carries confidence above
 * [Assessment.HIGH_CONFIDENCE]. This respects the domain `init` invariants so the test never trips the
 * constructor's `require` checks — the point here is serialization fidelity, not invariant violation.
 *
 * Pure serialization — no Bedrock calls (see testing-and-evals steering).
 *
 * Validates: Requirements 7.1, 7.2, 7.3, 7.4, 7.5
 */
class ReviewReportSerializationProperties {

    /**
     * Property 8: encoding a report through the shared response encoder and decoding it back with the
     * same `Json` yields an equal [ReviewReport]. `data class` equality compares every field
     * (dimension, verdict, explanation, suggestions, evidence basis, confidence, depth of knowledge),
     * so an equal report proves each assessment's fields were preserved across the round trip.
     */
    @Property(tries = 200)
    fun `a review report round-trips through the shared response encoder`(
        @ForAll("reviewReports") report: ReviewReport,
    ) {
        val encoded = encodeReviewReport(report)
        val decoded = reviewJson.decodeFromString<ReviewReport>(encoded)
        assertEquals(report, decoded, "serialize then deserialize must yield an equal ReviewReport")
    }

    /**
     * Property 9: for every assessment in an encoded report, the optional `confidence` /
     * `depthOfKnowledge` keys appear in the JSON object exactly when the corresponding field is
     * non-null, and are omitted (not emitted as `null`) when the field is null.
     */
    @Property(tries = 200)
    fun `absent optional assessment fields are omitted and present ones appear`(
        @ForAll("reviewReports") report: ReviewReport,
    ) {
        val encoded = reviewJson.encodeToString(report)
        val root = reviewJson.parseToJsonElement(encoded) as JsonObject
        val assessmentObjects = root.getValue("assessments").jsonArray.map { it as JsonObject }

        assertEquals(
            report.assessments.size,
            assessmentObjects.size,
            "every assessment must serialize to one JSON object",
        )

        report.assessments.zip(assessmentObjects).forEach { (assessment, json) ->
            if (assessment.confidence == null) {
                assertFalse(
                    json.containsKey("confidence"),
                    "a null confidence must be omitted, not emitted as null; got $json",
                )
            } else {
                assertTrue(
                    json.containsKey("confidence"),
                    "a present confidence must appear as a key; got $json",
                )
            }

            if (assessment.depthOfKnowledge == null) {
                assertFalse(
                    json.containsKey("depthOfKnowledge"),
                    "a null depthOfKnowledge must be omitted, not emitted as null; got $json",
                )
            } else {
                assertTrue(
                    json.containsKey("depthOfKnowledge"),
                    "a present depthOfKnowledge must appear as a key; got $json",
                )
            }
        }
    }

    // ---- Generators ---------------------------------------------------------------------------

    /** A report with 0..7 independent assessments — any mix of dimensions and optional-field presence. */
    @Provide
    fun reviewReports(): Arbitrary<ReviewReport> =
        assessments().list().ofMinSize(0).ofMaxSize(7).map { ReviewReport(it) }

    /**
     * A valid [Assessment]. Confidence and depth-of-knowledge are each independently present or absent
     * so both branches of Property 9 are exercised; confidence is kept within the domain invariants
     * (0.0..1.0, and not high when the basis is INSUFFICIENT_BASIS).
     */
    @Provide
    fun assessments(): Arbitrary<Assessment> =
        Combinators.combine(
            Arbitraries.of(*ReviewDimension.entries.toTypedArray()),
            Arbitraries.of(*Verdict.entries.toTypedArray()),
            text(0, 400),
            suggestions(),
            Arbitraries.of(*EvidenceBasis.entries.toTypedArray()),
            optionalDepthOfKnowledge(),
        ).`as` { dimension, verdict, explanation, suggestions, evidenceBasis, depthOfKnowledge ->
            Sextet(dimension, verdict, explanation, suggestions, evidenceBasis, depthOfKnowledge)
        }.flatMap { rest ->
            // Confidence depends on the evidence basis: for INSUFFICIENT_BASIS it must stay <= HIGH_CONFIDENCE.
            confidenceFor(rest.evidenceBasis).map { confidence ->
                Assessment(
                    dimension = rest.dimension,
                    verdict = rest.verdict,
                    explanation = rest.explanation,
                    suggestions = rest.suggestions,
                    evidenceBasis = rest.evidenceBasis,
                    confidence = confidence,
                    depthOfKnowledge = rest.depthOfKnowledge,
                )
            }
        }

    private fun suggestions(): Arbitrary<List<Suggestion>> =
        text(1, 200).map { Suggestion(it) }.list().ofMinSize(0).ofMaxSize(4)

    private fun optionalDepthOfKnowledge(): Arbitrary<DepthOfKnowledge?> =
        Arbitraries.oneOf(
            Arbitraries.just<DepthOfKnowledge?>(null),
            Arbitraries.of(*DepthOfKnowledge.entries.toTypedArray()).map { it as DepthOfKnowledge? },
        )

    /**
     * An optional confidence that respects the domain invariants: absent, or within `0.0..1.0`, and
     * never above [Assessment.HIGH_CONFIDENCE] when the basis is [EvidenceBasis.INSUFFICIENT_BASIS].
     */
    private fun confidenceFor(evidenceBasis: EvidenceBasis): Arbitrary<Double?> {
        val upperBound = if (evidenceBasis == EvidenceBasis.INSUFFICIENT_BASIS) {
            Assessment.HIGH_CONFIDENCE
        } else {
            1.0
        }
        val present: Arbitrary<Double?> =
            Arbitraries.doubles().between(0.0, upperBound).map { it as Double? }
        return Arbitraries.oneOf(Arbitraries.just<Double?>(null), present)
    }

    /** A string of letters whose length is within [min]..[max]. */
    private fun text(min: Int, max: Int): Arbitrary<String> =
        Arbitraries.strings().withCharRange('a', 'z').ofMinLength(min).ofMaxLength(max)

    /** Carrier so [Combinators.combine] (max 8 args) can pass all the non-confidence fields in one object. */
    private class Sextet(
        val dimension: ReviewDimension,
        val verdict: Verdict,
        val explanation: String,
        val suggestions: List<Suggestion>,
        val evidenceBasis: EvidenceBasis,
        val depthOfKnowledge: DepthOfKnowledge?,
    )
}
