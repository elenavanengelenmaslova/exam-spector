package nl.vintik.examspector.agent.application.decision

import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict
import kotlin.test.Test
import kotlin.test.assertEquals

class RepairDecisionTest {
    private fun assessment(dimension: ReviewDimension, verdict: Verdict) = Assessment(
        dimension = dimension,
        verdict = verdict,
        explanation = "x",
        evidenceBasis = if (verdict == Verdict.INSUFFICIENT_BASIS) {
            EvidenceBasis.INSUFFICIENT_BASIS
        } else {
            EvidenceBasis.MODEL_KNOWLEDGE
        },
    )

    private fun report(vararg a: Pair<ReviewDimension, Verdict>) =
        ReviewReport(a.map { assessment(it.first, it.second) })

    @Test
    fun `review-only when all verdicts are non-triggering`() {
        val r = report(
            ReviewDimension.FACTUAL_CORRECTNESS to Verdict.PASS,
            ReviewDimension.DIFFICULTY_APPROPRIATENESS to Verdict.APPROPRIATE,
        )
        assertEquals(RepairPath.ReviewOnly, RepairDecision.decide(r))
    }

    @Test
    fun `empty report is review-only`() {
        assertEquals(RepairPath.ReviewOnly, RepairDecision.decide(ReviewReport(emptyList())))
    }

    @Test
    fun `each repair-triggering verdict selects the repair path`() {
        listOf(Verdict.FAIL, Verdict.CONCERNS, Verdict.TOO_EASY, Verdict.TOO_DIFFICULT).forEach { v ->
            val r = report(
                ReviewDimension.FACTUAL_CORRECTNESS to Verdict.PASS,
                ReviewDimension.EXAM_STYLE_ALIGNMENT to v,
            )
            assertEquals(
                RepairPath.Repair(listOf(ReviewDimension.EXAM_STYLE_ALIGNMENT)),
                RepairDecision.decide(r),
                "verdict $v should trigger repair",
            )
        }
    }

    @Test
    fun `repair lists every triggering dimension in report order`() {
        val r = report(
            ReviewDimension.CLARITY_AND_AMBIGUITY to Verdict.CONCERNS,
            ReviewDimension.FACTUAL_CORRECTNESS to Verdict.PASS,
            ReviewDimension.DIFFICULTY_APPROPRIATENESS to Verdict.TOO_EASY,
        )
        assertEquals(
            RepairPath.Repair(
                listOf(ReviewDimension.CLARITY_AND_AMBIGUITY, ReviewDimension.DIFFICULTY_APPROPRIATENESS),
            ),
            RepairDecision.decide(r),
        )
    }

    @Test
    fun `insufficient basis alone does not trigger repair`() {
        val r = report(
            ReviewDimension.REFERENCE_MATERIAL_SUPPORT to Verdict.INSUFFICIENT_BASIS,
            ReviewDimension.FACTUAL_CORRECTNESS to Verdict.PASS,
        )
        assertEquals(RepairPath.ReviewOnly, RepairDecision.decide(r))
    }

    @Test
    fun `insufficient basis does not mask a triggering verdict elsewhere`() {
        val r = report(
            ReviewDimension.REFERENCE_MATERIAL_SUPPORT to Verdict.INSUFFICIENT_BASIS,
            ReviewDimension.FACTUAL_CORRECTNESS to Verdict.FAIL,
        )
        assertEquals(
            RepairPath.Repair(listOf(ReviewDimension.FACTUAL_CORRECTNESS)),
            RepairDecision.decide(r),
        )
    }
}
