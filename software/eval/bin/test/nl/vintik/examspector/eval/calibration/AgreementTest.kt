package nl.vintik.examspector.eval.calibration

import nl.vintik.examspector.eval.judge.JudgeFailureReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The legacy overall-label calculator. It still backs the pillar report's calibration section (ReportBuilder), but no
 * runner feeds it any more: the schema-1 examples are retired from measurement, and the per-criterion calibration is
 * [CriterionAgreementTest]. Pure: synthetic cases, no judge, no model.
 */
class AgreementTest {
    private val set = CalibrationLoader.loadDefault()

    private fun case(id: String, category: CalibrationCategory, human: CalibrationLabel, judge: CalibrationLabel?, reviewed: Boolean = false) =
        AgreementCase(id, category, human, judge?.let { AgreementJudgement.Labelled(it) } ?: AgreementJudgement.Invalid(JudgeFailureReason.UNPARSEABLE_OUTPUT), reviewed)

    /** The legacy examples paired with a judge that answers [answer] per example. Ids, categories and labels only. */
    private fun cases(answer: (CalibrationExample) -> CalibrationLabel?) =
        set.examples.map { case(it.id, it.category, it.label, answer(it), it.humanReviewed) }

    @Test
    fun `perfect agreement has no disagreements and no false approvals`() {
        val report = AgreementCalculator.compute("t", cases { it.label })
        assertEquals(set.examples.size, report.total)
        assertEquals(1.0, report.agreement.value)
        assertEquals(0, report.falseApprovals.numerator)
        assertTrue(report.disagreements.isEmpty())
        assertEquals(0, report.invalid)
    }

    @Test
    fun `a false approval is detected, listed without content and counted separately from false rejections`() {
        val victim = set.examples.first { it.label == CalibrationLabel.FAIL }
        val report = AgreementCalculator.compute("t", cases { if (it.id == victim.id) CalibrationLabel.PASS else it.label })
        assertEquals(1, report.falseApprovals.numerator)
        assertEquals(0, report.falseRejections.numerator)
        val d = report.disagreements.single()
        assertEquals(DisagreementKind.FALSE_APPROVAL, d.kind)
        assertEquals(victim.id, d.exampleId)
        assertEquals(victim.category, d.category)
        val text = report.render()
        assertTrue(text.contains("FALSE APPROVALS"))
        assertFalse(text.contains(victim.originalSummary) || text.contains(victim.agentOutput))
    }

    @Test
    fun `an all-borderline judge never creates a false approval or rejection`() {
        val report = AgreementCalculator.compute("t", cases { CalibrationLabel.BORDERLINE })
        assertEquals(0, report.falseApprovals.numerator)
        assertEquals(0, report.falseRejections.numerator)
        val borderlineHuman = set.examples.count { it.label == CalibrationLabel.BORDERLINE }
        assertEquals(borderlineHuman, report.confusion[CalibrationLabel.BORDERLINE, CalibrationLabel.BORDERLINE])
        assertEquals(report.total - borderlineHuman, report.disagreements.size)
    }

    @Test
    fun `invalid outputs are counted separately and never as agreement`() {
        val report = AgreementCalculator.compute("t", cases { null })
        assertEquals(report.total, report.invalid)
        assertEquals(mapOf(JudgeFailureReason.UNPARSEABLE_OUTPUT to report.total), report.invalidReasons)
        assertEquals(null, report.agreement.value)
        assertTrue(report.render().contains("unavailable"))
        assertTrue(report.disagreements.isEmpty())
    }

    @Test
    fun `report says NOT CALIBRATED while any label is unreviewed`() {
        val report = AgreementCalculator.compute("t", cases { it.label })
        assertEquals(set.examples.size, report.unreviewedCount)
        assertFalse(report.calibrated)
        assertTrue(report.render().startsWith("*** NOT CALIBRATED"))
        val reviewed = AgreementCalculator.compute("t", listOf(case("a", CalibrationCategory.CLEAR_PASS, CalibrationLabel.PASS, CalibrationLabel.PASS, reviewed = true)))
        assertTrue(reviewed.calibrated)
        assertFalse(reviewed.render().contains("NOT CALIBRATED"))
    }

    @Test
    fun `empty denominators are reported as unavailable`() {
        val report = AgreementCalculator.compute("t", listOf(case("a", CalibrationCategory.CLEAR_PASS, CalibrationLabel.PASS, CalibrationLabel.PASS, reviewed = true)))
        assertEquals(null, report.falseApprovals.value) // no human FAIL
        assertTrue(report.render().contains("unavailable (0 cases)"))
        assertFalse(AgreementCalculator.compute("t", emptyList()).calibrated)
    }

    @Test
    fun `per-category breakdown covers every category present`() {
        val report = AgreementCalculator.compute("t", cases { it.label })
        assertEquals(set.examples.map { it.category }.toSet(), report.byCategory.map { it.category }.toSet())
        assertEquals(report.total, report.byCategory.sumOf { it.total })
    }
}
