package nl.vintik.questiondoctor.infra.aws.review

import kotlin.enums.enumEntries
import kotlinx.serialization.json.Json
import nl.vintik.questiondoctor.domain.model.Assessment
import nl.vintik.questiondoctor.domain.model.DepthOfKnowledge
import nl.vintik.questiondoctor.domain.model.EvidenceBasis
import nl.vintik.questiondoctor.domain.model.ReviewDimension
import nl.vintik.questiondoctor.domain.model.Suggestion
import nl.vintik.questiondoctor.domain.model.Verdict

/**
 * Validates a single dimension's raw Bedrock output against the `Output_Schema` (see the design doc,
 * section 5) and, on success, maps it onto the domain [Assessment].
 *
 * Validation in code is authoritative — never the model's claim that it emitted valid JSON. Every
 * failure path returns [SchemaResult.Invalid] with a specific, content-free [SchemaResult.Invalid.reason]
 * that feeds the adapter's bounded self-correction loop (it is sent back to the model as feedback,
 * never logged verbatim).
 *
 * The honesty invariant (an `INSUFFICIENT_BASIS` assessment may not carry high confidence) is checked
 * here, before constructing [Assessment], so a dishonest model response is rejected and self-corrected
 * rather than surfacing as an uncaught `IllegalArgumentException` from [Assessment]'s `init`.
 */
internal class OutputSchemaValidator(private val maxOutputChars: Int) {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** Verdicts permitted for the difficulty dimension. */
    private val difficultyVerdicts = setOf(
        Verdict.TOO_EASY,
        Verdict.APPROPRIATE,
        Verdict.TOO_DIFFICULT,
        Verdict.INSUFFICIENT_BASIS,
    )

    /** Verdicts permitted for every general (non-difficulty) dimension. */
    private val generalVerdicts = setOf(
        Verdict.PASS,
        Verdict.CONCERNS,
        Verdict.FAIL,
        Verdict.INSUFFICIENT_BASIS,
    )

    fun validate(dimension: ReviewDimension, rawText: String): SchemaResult {
        if (rawText.length > maxOutputChars) {
            return SchemaResult.Invalid("output exceeds the maximum of $maxOutputChars characters")
        }

        val response = json.runCatching { decodeFromString<DimensionResponse>(rawText) }
            .getOrElse { return SchemaResult.Invalid("response is not valid JSON for the output schema") }

        if (response.dimension != dimension.name) {
            return SchemaResult.Invalid(
                "dimension must be \"${dimension.name}\", was \"${response.dimension}\"",
            )
        }

        val verdict = enumOrNull<Verdict>(response.verdict)
            ?: return SchemaResult.Invalid("verdict \"${response.verdict}\" is not a recognised verdict")

        val allowedVerdicts = allowedVerdictsFor(dimension)
        if (verdict !in allowedVerdicts) {
            return SchemaResult.Invalid(
                "verdict must be one of ${allowedVerdicts.names()} for dimension ${dimension.name}",
            )
        }

        val evidenceBasis = enumOrNull<EvidenceBasis>(response.evidenceBasis)
            ?: return SchemaResult.Invalid(
                "evidenceBasis \"${response.evidenceBasis}\" is not a recognised evidence basis",
            )

        if (response.explanation.isBlank()) {
            return SchemaResult.Invalid("explanation must be non-empty")
        }

        val confidence = response.confidence
        if (confidence != null && confidence !in 0.0..1.0) {
            return SchemaResult.Invalid("confidence must be within 0.0..1.0 when present, was $confidence")
        }

        val depthOfKnowledge = when (dimension) {
            ReviewDimension.DIFFICULTY_APPROPRIATENESS -> {
                val raw = response.depthOfKnowledge
                    ?: return SchemaResult.Invalid(
                        "depthOfKnowledge is required for dimension ${dimension.name}",
                    )
                enumOrNull<DepthOfKnowledge>(raw)
                    ?: return SchemaResult.Invalid(
                        "depthOfKnowledge \"$raw\" is not a recognised depth of knowledge",
                    )
            }

            else -> {
                if (response.depthOfKnowledge != null) {
                    return SchemaResult.Invalid(
                        "depthOfKnowledge is only allowed for dimension " +
                            "${ReviewDimension.DIFFICULTY_APPROPRIATENESS.name}",
                    )
                }
                null
            }
        }

        // Honesty invariant, enforced BEFORE constructing Assessment so a dishonest response is
        // rejected (and self-corrected) rather than throwing from Assessment.init (Req 7.6).
        if (evidenceBasis == EvidenceBasis.INSUFFICIENT_BASIS &&
            (confidence ?: 0.0) >= Assessment.HIGH_CONFIDENCE
        ) {
            return SchemaResult.Invalid(
                "confidence must be below ${Assessment.HIGH_CONFIDENCE} when evidenceBasis is " +
                    EvidenceBasis.INSUFFICIENT_BASIS.name,
            )
        }

        val assessment = Assessment(
            dimension = dimension,
            verdict = verdict,
            explanation = response.explanation,
            suggestions = response.suggestions.map { Suggestion(it) },
            evidenceBasis = evidenceBasis,
            confidence = confidence,
            depthOfKnowledge = depthOfKnowledge,
        )
        return SchemaResult.Ok(assessment)
    }

    private fun allowedVerdictsFor(dimension: ReviewDimension): Set<Verdict> = when (dimension) {
        ReviewDimension.DIFFICULTY_APPROPRIATENESS -> difficultyVerdicts
        else -> generalVerdicts
    }

    private inline fun <reified E : Enum<E>> enumOrNull(value: String): E? =
        enumEntries<E>().firstOrNull { it.name == value }

    private fun Set<Verdict>.names(): String = joinToString(", ") { it.name }
}
