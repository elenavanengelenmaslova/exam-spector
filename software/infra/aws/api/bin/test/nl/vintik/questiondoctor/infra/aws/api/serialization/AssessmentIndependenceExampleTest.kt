package nl.vintik.questiondoctor.infra.aws.api.serialization

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import nl.vintik.questiondoctor.domain.model.Assessment
import nl.vintik.questiondoctor.domain.model.DepthOfKnowledge
import nl.vintik.questiondoctor.domain.model.EvidenceBasis
import nl.vintik.questiondoctor.domain.model.ReviewDimension
import nl.vintik.questiondoctor.domain.model.ReviewReport
import nl.vintik.questiondoctor.domain.model.Suggestion
import nl.vintik.questiondoctor.domain.model.Verdict
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Example test for assessment independence in the response (design "Unit / example tests"; R7.6).
 *
 * R7.6 requires that each `Assessment` is presented independently — one dimension's fields must not
 * depend on whether any other dimension is present. This test builds two reports that share the five
 * always-on dimensions and differ only in that one adds the two conditional dimensions
 * (`LEARNING_OBJECTIVE_ALIGNMENT`, `REFERENCE_MATERIAL_SUPPORT`):
 *
 * - a **5-dimension** report (the always-on quality dimensions only — the "no exam context" case), and
 * - a **7-dimension** report (the always-on five plus the two conditional ones — the "exam context
 *   supplied" case).
 *
 * The five shared assessments are the same objects in both reports. The test serializes both reports
 * through the exact shared [reviewJson] the handler uses and asserts that, for each of the five shared
 * dimensions, the serialized JSON object is **identical** whether it appears in the 5- or 7-dimension
 * report. If serialization let one dimension's presence change another's fields, these per-assessment
 * objects would differ — so equality across the two reports is the concrete witness of R7.6.
 *
 * Pure serialization — no Bedrock calls (see testing-and-evals steering).
 */
class AssessmentIndependenceExampleTest {

    @Test
    fun `each shared assessment serializes identically in the 5-dimension and 7-dimension reports`() {
        val fiveDimensionReport = ReviewReport(alwaysOnAssessments)
        val sevenDimensionReport = ReviewReport(alwaysOnAssessments + conditionalAssessments)

        val fiveByDimension = serializeByDimension(fiveDimensionReport)
        val sevenByDimension = serializeByDimension(sevenDimensionReport)

        assertEquals(
            ALWAYS_ON_DIMENSIONS.toSet(),
            fiveByDimension.keys,
            "the 5-dimension report must serialize exactly the five always-on dimensions",
        )
        assertEquals(
            (ALWAYS_ON_DIMENSIONS + CONDITIONAL_DIMENSIONS).toSet(),
            sevenByDimension.keys,
            "the 7-dimension report must serialize all seven dimensions",
        )

        // R7.6: every shared assessment's serialized object is identical regardless of which other
        // dimensions are present alongside it.
        ALWAYS_ON_DIMENSIONS.forEach { dimension ->
            assertEquals(
                fiveByDimension.getValue(dimension),
                sevenByDimension.getValue(dimension),
                "assessment for $dimension must serialize identically in the 5- and 7-dimension reports",
            )
        }
    }

    /** Serializes a report through the shared [reviewJson] and indexes each assessment object by dimension. */
    private fun serializeByDimension(report: ReviewReport): Map<ReviewDimension, JsonObject> {
        val encoded = encodeReviewReport(report)
        val root = reviewJson.parseToJsonElement(encoded) as JsonObject
        return root.getValue("assessments").jsonArray
            .map { it as JsonObject }
            .associateBy { obj -> ReviewDimension.valueOf(dimensionOf(obj)) }
    }

    private fun dimensionOf(assessment: JsonObject): String =
        (assessment.getValue("dimension") as JsonPrimitive).jsonPrimitive.content

    private companion object {
        val ALWAYS_ON_DIMENSIONS = listOf(
            ReviewDimension.FACTUAL_CORRECTNESS,
            ReviewDimension.CLARITY_AND_AMBIGUITY,
            ReviewDimension.ANSWER_AND_DISTRACTOR_QUALITY,
            ReviewDimension.DIFFICULTY_APPROPRIATENESS,
            ReviewDimension.EXAM_STYLE_ALIGNMENT,
        )

        val CONDITIONAL_DIMENSIONS = listOf(
            ReviewDimension.LEARNING_OBJECTIVE_ALIGNMENT,
            ReviewDimension.REFERENCE_MATERIAL_SUPPORT,
        )

        /**
         * One assessment per always-on dimension, each exercising a different field shape (present vs.
         * absent `confidence`, present vs. absent `depthOfKnowledge`, empty vs. non-empty suggestions)
         * so independence is a meaningful claim across varied objects, not just uniform ones.
         */
        val alwaysOnAssessments = listOf(
            Assessment(
                dimension = ReviewDimension.FACTUAL_CORRECTNESS,
                verdict = Verdict.PASS,
                explanation = "The marked answer is correct.",
                suggestions = listOf(Suggestion("Cite the source for the correct option.")),
                evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE,
                confidence = 0.8,
            ),
            Assessment(
                dimension = ReviewDimension.CLARITY_AND_AMBIGUITY,
                verdict = Verdict.CONCERNS,
                explanation = "The stem is slightly ambiguous.",
                evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE,
            ),
            Assessment(
                dimension = ReviewDimension.ANSWER_AND_DISTRACTOR_QUALITY,
                verdict = Verdict.FAIL,
                explanation = "One distractor is implausible.",
                suggestions = listOf(Suggestion("Replace distractor C."), Suggestion("Tighten distractor D.")),
                evidenceBasis = EvidenceBasis.INSUFFICIENT_BASIS,
            ),
            Assessment(
                dimension = ReviewDimension.DIFFICULTY_APPROPRIATENESS,
                verdict = Verdict.APPROPRIATE,
                explanation = "Difficulty fits the target level.",
                evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE,
                confidence = 0.6,
                depthOfKnowledge = DepthOfKnowledge.APPLICATION,
            ),
            Assessment(
                dimension = ReviewDimension.EXAM_STYLE_ALIGNMENT,
                verdict = Verdict.PASS,
                explanation = "Wording matches the exam style.",
                evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE,
            ),
        )

        /** The two conditional assessments added only in the 7-dimension report. */
        val conditionalAssessments = listOf(
            Assessment(
                dimension = ReviewDimension.LEARNING_OBJECTIVE_ALIGNMENT,
                verdict = Verdict.PASS,
                explanation = "Aligned with the supplied objective.",
                evidenceBasis = EvidenceBasis.SUPPLIED_GUIDELINES,
                confidence = 0.9,
            ),
            Assessment(
                dimension = ReviewDimension.REFERENCE_MATERIAL_SUPPORT,
                verdict = Verdict.CONCERNS,
                explanation = "Partly supported by the supplied reference material.",
                suggestions = listOf(Suggestion("Add a reference for the correct answer.")),
                evidenceBasis = EvidenceBasis.SUPPLIED_GUIDELINES,
            ),
        )
    }
}
