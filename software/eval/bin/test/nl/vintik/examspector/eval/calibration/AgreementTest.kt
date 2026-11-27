package nl.vintik.examspector.eval.calibration

import kotlinx.coroutines.runBlocking
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.cost.CostRole
import nl.vintik.examspector.eval.cost.Figure
import nl.vintik.examspector.eval.judge.JudgeFailureReason
import nl.vintik.examspector.eval.judge.JudgeLabel
import nl.vintik.examspector.eval.judge.JudgeModelPolicy
import nl.vintik.examspector.eval.judge.JudgeOutcome
import nl.vintik.examspector.eval.judge.JudgePort
import nl.vintik.examspector.eval.judge.JudgeResult
import nl.vintik.examspector.eval.judge.JudgeRubric
import nl.vintik.examspector.eval.judge.JudgeRubricLoader
import nl.vintik.examspector.eval.judge.JudgeSubject
import nl.vintik.examspector.eval.judge.JudgeUsage
import nl.vintik.examspector.eval.judge.JudgeVerdict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Local, zero model cost: the judge is a fake. */
class AgreementTest {
    private val rubric = JudgeRubricLoader.load("v1").rubric
    private val split = assertNotNull(SplitLoader.loadDefault().split)

    /** Fake judge: answers per example id via [answer]; null means an invalid output. */
    private class FakeJudge(private val answer: (String) -> JudgeLabel?) : JudgePort {
        override val modelId = JudgeModelPolicy.DEFAULT_JUDGE_MODEL_ID
        var calls = 0
        override suspend fun judge(rubric: JudgeRubric, subject: JudgeSubject): JudgeResult {
            calls++
            val label = answer(subject.caseId)
                ?: return JudgeResult(JudgeOutcome.Failure(JudgeFailureReason.UNPARSEABLE_OUTPUT, "bad"), modelId)
            return JudgeResult(JudgeOutcome.Verdict(JudgeVerdict(rubric.version, label, "because")), modelId, JudgeUsage(10, 5))
        }
    }

    private fun humanOf(id: String) = split.tuning.examples.first { it.id == id }.label.name.let { JudgeLabel.valueOf(it) }
    private fun run(judge: FakeJudge, ledger: CostLedger = CostLedger(null)) =
        runBlocking { AgreementRunner(judge, rubric, ledger).runTuning(split.tuning) }

    @Test
    fun `perfect agreement has no disagreements and no false approvals`() {
        val report = run(FakeJudge { humanOf(it) })
        assertEquals(split.tuning.examples.size, report.total)
        assertEquals(1.0, report.agreement.value)
        assertEquals(0, report.falseApprovals.numerator)
        assertTrue(report.disagreements.isEmpty())
        assertEquals(0, report.invalid)
    }

    @Test
    fun `a false approval is detected, listed without content and counted separately from false rejections`() {
        val victim = split.tuning.examples.first { it.label == CalibrationLabel.FAIL }
        val report = run(FakeJudge { if (it == victim.id) JudgeLabel.PASS else humanOf(it) })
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
        val report = run(FakeJudge { JudgeLabel.BORDERLINE })
        assertEquals(0, report.falseApprovals.numerator)
        assertEquals(0, report.falseRejections.numerator)
        val borderlineHuman = split.tuning.examples.count { it.label == CalibrationLabel.BORDERLINE }
        assertEquals(borderlineHuman, report.confusion[CalibrationLabel.BORDERLINE, CalibrationLabel.BORDERLINE])
        assertEquals(report.total - borderlineHuman, report.disagreements.size)
    }

    @Test
    fun `invalid outputs are counted separately and never as agreement`() {
        val report = run(FakeJudge { null })
        assertEquals(report.total, report.invalid)
        assertEquals(mapOf(JudgeFailureReason.UNPARSEABLE_OUTPUT to report.total), report.invalidReasons)
        assertEquals(null, report.agreement.value)
        assertTrue(report.render().contains("unavailable"))
        assertTrue(report.disagreements.isEmpty())
    }

    @Test
    fun `report says NOT CALIBRATED while any label is unreviewed`() {
        val report = run(FakeJudge { humanOf(it) })
        assertEquals(split.tuning.examples.count { !it.humanReviewed }, report.unreviewedCount)
        if (report.unreviewedCount > 0) {
            assertFalse(report.calibrated)
            assertTrue(report.render().startsWith("*** NOT CALIBRATED"))
        }
        val reviewed = AgreementCalculator.compute("t", listOf(case("a", CalibrationLabel.PASS, JudgeLabel.PASS, reviewed = true)))
        assertTrue(reviewed.calibrated)
        assertFalse(reviewed.render().contains("NOT CALIBRATED"))
    }

    @Test
    fun `empty denominators are reported as unavailable`() {
        val report = AgreementCalculator.compute("t", listOf(case("a", CalibrationLabel.PASS, JudgeLabel.PASS, reviewed = true)))
        assertEquals(null, report.falseApprovals.value) // no human FAIL
        assertTrue(report.render().contains("unavailable (0 cases)"))
        assertFalse(AgreementCalculator.compute("t", emptyList()).calibrated)
    }

    @Test
    fun `per-category breakdown covers every category present`() {
        val report = run(FakeJudge { humanOf(it) })
        assertEquals(split.tuning.examples.map { it.category }.toSet(), report.byCategory.map { it.category }.toSet())
        assertEquals(report.total, report.byCategory.sumOf { it.total })
    }

    @Test
    fun `judge cost is recorded under the JUDGE role and agent cost stays empty`() {
        val ledger = CostLedger(null)
        run(FakeJudge { humanOf(it) }, ledger)
        val summary = ledger.report()
        assertEquals(split.tuning.examples.size, summary.judge.calls)
        assertEquals(0, summary.agent.calls)
        assertTrue(ledger.snapshot().all { it.role == CostRole.JUDGE })
        assertTrue(summary.judge.tokens is Figure.Value)
    }

    @Test
    fun `held-out set is measured exactly once`() {
        val fresh = assertNotNull(SplitLoader.loadDefault().split)
        val runner = AgreementRunner(FakeJudge { JudgeLabel.PASS }, rubric, CostLedger(null))
        assertEquals(fresh.heldOut.size, runner.runHeldOutOnce(fresh.heldOut).total)
        assertFailsWith<IllegalStateException> { runner.runHeldOutOnce(fresh.heldOut) }
    }

    private fun case(id: String, human: CalibrationLabel, judge: JudgeLabel, reviewed: Boolean) = AgreementCase(
        id, CalibrationCategory.CLEAR_PASS, human, AgreementJudgement.Labelled(judge.toCalibrationLabel()), reviewed,
    )
}
