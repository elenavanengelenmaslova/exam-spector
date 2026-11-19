package nl.vintik.questiondoctor.infra.aws.review

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.questiondoctor.domain.model.DepthOfKnowledge
import nl.vintik.questiondoctor.domain.model.EvidenceBasis
import nl.vintik.questiondoctor.domain.model.ReviewDimension
import nl.vintik.questiondoctor.domain.model.Verdict
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Property 9 for [OutputSchemaValidator.validate]: **output-schema validation rejects malformed
 * output.**
 *
 * For any malformed model output, the validator must return [SchemaResult.Invalid] and must **never**
 * produce a [SchemaResult.Ok] (and therefore never an [nl.vintik.questiondoctor.domain.model.Assessment]).
 * This is the deterministic, no-model, bottom-of-the-pyramid guard that stops schema-invalid content
 * from ever surfacing as a valid assessment (Req 9.1, 2.5, 3.3, 7.1, 7.2); Bedrock is never called.
 *
 * ## Strategy
 *
 * The size check is deliberately taken out of the picture by constructing the validator with a very
 * generous [maxOutputChars] cap, so every rejection here is attributable to a *schema* malformation,
 * not to length (the output-size cap is covered separately by task 7.5).
 *
 * Two independent generators cover the malformation space from the design's `Output_Schema` table:
 *
 *  - **Non-JSON / unparseable text** — raw strings that are not a JSON object matching the wire shape
 *    (plain prose, truncated JSON, JSON arrays/scalars, empty/blank text). These exercise the
 *    parse-failure path directly.
 *  - **Structurally-malformed [DimensionResponse] JSON** — built by taking a *valid* response for a
 *    randomly chosen dimension and applying exactly **one** malformation injector that is guaranteed
 *    to break validity in isolation: wrong dimension name, a verdict outside the per-dimension allowed
 *    subset (including a verdict from the *other* dimension family and an entirely unknown verdict),
 *    an invalid `evidenceBasis`, a blank `explanation`, a `confidence` outside `[0,1]`, the
 *    `INSUFFICIENT_BASIS`-with-high-confidence honesty breach, and the depth-of-knowledge rule
 *    (missing/invalid for `DIFFICULTY_APPROPRIATENESS`, present for any other dimension).
 *
 * Each injector maps to one validation rule, and because it is applied to an otherwise-valid base, the
 * *only* reason the result can be `Invalid` is that injected flaw — so the property is a faithful,
 * one-malformation-at-a-time rejection check rather than a coincidental multi-failure.
 *
 * Validates: Requirements 9.1, 2.5, 3.3, 7.1, 7.2.
 */
class OutputSchemaRejectionPropertyTest {

    // Generous cap so the output-size check (task 7.5) is never the cause of rejection here.
    private val validator = OutputSchemaValidator(maxOutputChars = 1_000_000)

    // --- Non-JSON / unparseable text -------------------------------------------------------------

    @Property(tries = 200)
    fun `non-JSON or unparseable text is always rejected`(
        @ForAll("dimensions") dimension: ReviewDimension,
        @ForAll("nonSchemaJsonText") rawText: String,
    ) {
        val result = validator.validate(dimension, rawText)

        assertInstanceOf(
            SchemaResult.Invalid::class.java,
            result,
            "non-JSON / non-schema text must be rejected, was $result for text <$rawText>",
        )
    }

    // --- Structurally-malformed DimensionResponse JSON -------------------------------------------

    @Property(tries = 300)
    fun `malformed schema JSON is always rejected and never yields an assessment`(
        @ForAll("malformedCases") case: MalformedCase,
    ) {
        val result = validator.validate(case.dimension, case.rawJson)

        assertInstanceOf(
            SchemaResult.Invalid::class.java,
            result,
            "malformation ${case.malformation} must be rejected, was $result for JSON ${case.rawJson}",
        )
        // Restating the core guarantee: a malformed response never produces an Assessment.
        assertTrue(result !is SchemaResult.Ok, "a malformed response must never map to an Assessment")
    }

    // --- Generators ------------------------------------------------------------------------------

    @Provide
    fun dimensions(): Arbitrary<ReviewDimension> = Arbitraries.of(*ReviewDimension.entries.toTypedArray())

    /**
     * Strings that are never a valid [DimensionResponse] JSON object: empty/blank text, plain prose,
     * markdown-fenced noise, truncated JSON, and JSON values that are not an object with the required
     * fields (arrays, scalars, an empty object).
     */
    @Provide
    fun nonSchemaJsonText(): Arbitrary<String> = Arbitraries.of(
        "",
        "   ",
        "\n\t",
        "not json at all",
        "I'm sorry, I cannot help with that.",
        "```json",
        "{",
        "{ \"dimension\": ",
        "{ \"dimension\": \"FACTUAL_CORRECTNESS\" ",
        "[]",
        "[1, 2, 3]",
        "42",
        "true",
        "null",
        "\"FACTUAL_CORRECTNESS\"",
        "{}",
        "{ \"unrelated\": \"value\" }",
        "<xml>FACTUAL_CORRECTNESS</xml>",
    )

    /** One malformed JSON case paired with the dimension it was generated against. */
    data class MalformedCase(
        val dimension: ReviewDimension,
        val malformation: Malformation,
        val rawJson: String,
    )

    /** The class of malformation injected into an otherwise-valid [DimensionResponse] JSON object. */
    enum class Malformation {
        WRONG_DIMENSION_NAME,
        UNKNOWN_VERDICT,
        VERDICT_FROM_OTHER_FAMILY,
        INVALID_EVIDENCE_BASIS,
        BLANK_EXPLANATION,
        CONFIDENCE_ABOVE_ONE,
        CONFIDENCE_BELOW_ZERO,
        INSUFFICIENT_BASIS_HIGH_CONFIDENCE,
        DOK_MISSING_FOR_DIFFICULTY,
        DOK_INVALID_FOR_DIFFICULTY,
        DOK_PRESENT_FOR_NON_DIFFICULTY,
    }

    @Provide
    fun malformedCases(): Arbitrary<MalformedCase> {
        val dimensions = Arbitraries.of(*ReviewDimension.entries.toTypedArray())
        val malformations = Arbitraries.of(*Malformation.entries.toTypedArray())
        return Combinators.combine(dimensions, malformations)
            .`as` { dimension, malformation -> buildMalformedCase(dimension, malformation) }
            // DOK_PRESENT_FOR_NON_DIFFICULTY is only malformed for non-difficulty dimensions, and the
            // two difficulty-DOK breaches are only malformed for the difficulty dimension; drop the
            // non-applicable pairings so every surviving case is genuinely malformed.
            .filter { it != null }
            .map { it!! }
    }

    /**
     * Build one malformed JSON object by starting from a valid field map for [dimension] and breaking
     * exactly one field per [malformation]. Returns null for pairings where the malformation would not
     * actually invalidate the response (so the filter above discards them).
     */
    private fun buildMalformedCase(
        dimension: ReviewDimension,
        malformation: Malformation,
    ): MalformedCase? {
        val isDifficulty = dimension == ReviewDimension.DIFFICULTY_APPROPRIATENESS
        val fields = validFields(dimension).toMutableMap()

        when (malformation) {
            Malformation.WRONG_DIMENSION_NAME ->
                fields["dimension"] = jsonString(otherDimension(dimension).name)

            Malformation.UNKNOWN_VERDICT ->
                fields["verdict"] = jsonString("DEFINITELY_NOT_A_VERDICT")

            // A verdict that IS a real enum value but belongs to the other dimension family, so it is
            // outside this dimension's allowed subset.
            Malformation.VERDICT_FROM_OTHER_FAMILY ->
                fields["verdict"] = jsonString(
                    if (isDifficulty) Verdict.PASS.name else Verdict.TOO_EASY.name,
                )

            Malformation.INVALID_EVIDENCE_BASIS ->
                fields["evidenceBasis"] = jsonString("MADE_UP_BASIS")

            Malformation.BLANK_EXPLANATION ->
                fields["explanation"] = jsonString("   ")

            Malformation.CONFIDENCE_ABOVE_ONE ->
                fields["confidence"] = "1.5"

            Malformation.CONFIDENCE_BELOW_ZERO ->
                fields["confidence"] = "-0.25"

            // evidenceBasis = INSUFFICIENT_BASIS with confidence >= HIGH_CONFIDENCE (0.5) breaches the
            // honesty invariant, which the validator rejects before constructing an Assessment.
            Malformation.INSUFFICIENT_BASIS_HIGH_CONFIDENCE -> {
                fields["evidenceBasis"] = jsonString(EvidenceBasis.INSUFFICIENT_BASIS.name)
                fields["confidence"] = "0.9"
            }

            Malformation.DOK_MISSING_FOR_DIFFICULTY -> {
                if (!isDifficulty) return null
                fields.remove("depthOfKnowledge")
            }

            Malformation.DOK_INVALID_FOR_DIFFICULTY -> {
                if (!isDifficulty) return null
                fields["depthOfKnowledge"] = jsonString("NOT_A_REAL_DOK")
            }

            Malformation.DOK_PRESENT_FOR_NON_DIFFICULTY -> {
                if (isDifficulty) return null
                fields["depthOfKnowledge"] = jsonString(DepthOfKnowledge.RECALL.name)
            }
        }

        return MalformedCase(dimension, malformation, toJsonObject(fields))
    }

    /**
     * A valid field map (field name → raw JSON literal) for [dimension]: correct dimension name, an
     * allowed verdict, a non-blank explanation, a valid evidence basis, an in-range confidence, and
     * `depthOfKnowledge` exactly when the dimension is difficulty. Applying a single injector to this
     * map isolates the injected flaw as the sole reason for rejection.
     */
    private fun validFields(dimension: ReviewDimension): Map<String, String> {
        val isDifficulty = dimension == ReviewDimension.DIFFICULTY_APPROPRIATENESS
        val verdict = if (isDifficulty) Verdict.APPROPRIATE else Verdict.PASS
        val base = linkedMapOf(
            "dimension" to jsonString(dimension.name),
            "verdict" to jsonString(verdict.name),
            "explanation" to jsonString("A clear, non-empty explanation."),
            "suggestions" to "[]",
            "evidenceBasis" to jsonString(EvidenceBasis.MODEL_KNOWLEDGE.name),
            "confidence" to "0.7",
        )
        if (isDifficulty) {
            base["depthOfKnowledge"] = jsonString(DepthOfKnowledge.UNDERSTANDING.name)
        }
        return base
    }

    private fun otherDimension(dimension: ReviewDimension): ReviewDimension =
        ReviewDimension.entries.first { it != dimension }

    private fun jsonString(value: String): String = "\"$value\""

    private fun toJsonObject(fields: Map<String, String>): String =
        fields.entries.joinToString(prefix = "{", postfix = "}") { (key, raw) -> "\"$key\": $raw" }
}
