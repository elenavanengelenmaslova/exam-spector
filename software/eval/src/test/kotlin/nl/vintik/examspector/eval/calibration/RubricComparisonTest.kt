package nl.vintik.examspector.eval.calibration

import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.judge.JudgeFailureReason
import nl.vintik.examspector.eval.judge.JudgeLabel
import nl.vintik.examspector.eval.judge.JudgeModelPolicy
import nl.vintik.examspector.eval.judge.JudgeOutcome
import nl.vintik.examspector.eval.judge.JudgePort
import nl.vintik.examspector.eval.judge.JudgeResult
import nl.vintik.examspector.eval.judge.JudgeRubric
import nl.vintik.examspector.eval.judge.JudgeRubricException
import nl.vintik.examspector.eval.judge.JudgeRubricLoader
import nl.vintik.examspector.eval.judge.JudgeSubject
import nl.vintik.examspector.eval.judge.JudgeVerdict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Local, zero model cost: fake judges only. The v9 rubric is a test fixture in src/test/resources/judge. */
class RubricComparisonTest {
    private val v1 = JudgeRubricLoader.load("v1").rubric
    private val v9 = JudgeRubricLoader.load("v9").rubric

    /** Answers per (rubric version, example id); null means invalid output. */
    private class FakeJudge(private val answer: (String, String) -> JudgeLabel?) : JudgePort {
        override val modelId = JudgeModelPolicy.DEFAULT_JUDGE_MODEL_ID
        val seen = mutableListOf<Pair<String, String>>()
        override suspend fun judge(rubric: JudgeRubric, subject: JudgeSubject): JudgeResult {
            seen += rubric.version to subject.caseId
            val label = answer(rubric.version, subject.caseId)
                ?: return JudgeResult(JudgeOutcome.Failure(JudgeFailureReason.UNPARSEABLE_OUTPUT, "bad"), modelId)
            return JudgeResult(JudgeOutcome.Verdict(JudgeVerdict(rubric.version, label, "because")), modelId)
        }
    }

    private fun heldOut() = assertNotNull(SplitLoader.loadDefault().split).heldOut
    private fun humanOf(id: String): JudgeLabel =
        assertNotNull(SplitLoader.loadDefault().split).heldOut.measureOnce { ex -> ex.first { it.id == id }.label }.name.let(JudgeLabel::valueOf)

    private fun ids(): List<CalibrationExample> = heldOut().measureOnce { it }

    private fun compare(judge: FakeJudge) =
        RubricComparisonRunner(judge, CostLedger(null)).compareOnHeldOutOnce(heldOut(), v1, v9)

    private fun report(v: String, vararg cases: AgreementCase) =
        AgreementCalculator.compute("t", cases.toList(), v)

    private fun c(id: String, human: CalibrationLabel, judge: CalibrationLabel?, reviewed: Boolean = true) = AgreementCase(
        id, CalibrationCategory.CLEAR_PASS, human,
        judge?.let { AgreementJudgement.Labelled(it) } ?: AgreementJudgement.Invalid(JudgeFailureReason.UNPARSEABLE_OUTPUT), reviewed,
    )

    @Test
    fun `both rubrics are measured over a single held-out read and a second comparison throws`() {
        val judge = FakeJudge { _, id -> humanOf(id) }
        val set = heldOut()
        val runner = RubricComparisonRunner(judge, CostLedger(null))
        val result = runner.compareOnHeldOutOnce(set, v1, v9)
        assertEquals(set.size, result.heldOutSize)
        assertEquals(set.size * 2, judge.seen.size)
        assertEquals(setOf(v1.version, v9.version), judge.seen.map { it.first }.toSet())
        assertEquals(judge.seen.filter { it.first == v1.version }.map { it.second }, judge.seen.filter { it.first == v9.version }.map { it.second })
        assertFailsWith<IllegalStateException> { runner.compareOnHeldOutOnce(set, v1, v9) }
        assertFailsWith<IllegalStateException> { AgreementRunner(judge, v1, CostLedger(null)).runHeldOutOnce(set) }
    }

    @Test
    fun `the same rubric version twice is refused`() {
        assertFailsWith<IllegalArgumentException> {
            RubricComparisonRunner(FakeJudge { _, _ -> JudgeLabel.PASS }, CostLedger(null)).compareOnHeldOutOnce(heldOut(), v1, v1)
        }
    }

    @Test
    fun `a rubric whose hash is not recorded is refused`() {
        assertFailsWith<JudgeRubricException> { JudgeRubricLoader.load("v8") }
    }

    @Test
    fun `report says NOT CALIBRATED while labels are unreviewed`() {
        val result = compare(FakeJudge { _, id -> humanOf(id) })
        if (!result.calibrated) {
            assertTrue(result.render().startsWith("*** NOT CALIBRATED"))
            assertFalse(result.improvementClaimable)
        }
    }

    @Test
    fun `fewer false approvals is an improvement only on calibrated labels, with false rejection trade-off visible`() {
        val before = report("b", c("1", CalibrationLabel.FAIL, CalibrationLabel.PASS), c("2", CalibrationLabel.PASS, CalibrationLabel.PASS), c("3", CalibrationLabel.PASS, CalibrationLabel.PASS))
        val after = report("a", c("1", CalibrationLabel.FAIL, CalibrationLabel.FAIL), c("2", CalibrationLabel.PASS, CalibrationLabel.FAIL), c("3", CalibrationLabel.PASS, CalibrationLabel.PASS))
        val r = RubricComparator.compare(6, before, after)
        assertEquals(RubricComparisonVerdict.IMPROVED_FALSE_APPROVALS, r.verdict)
        assertTrue(r.improvementClaimable)
        assertEquals(-1, r.falseApprovals.exampleDelta)
        assertEquals(1, r.falseRejections.exampleDelta)
        assertTrue(r.tradeoffs.any { it.contains("false rejections rose") })
        assertTrue(r.render().contains("not netted"))
        val uncalibrated = RubricComparator.compare(6, report("b", c("1", CalibrationLabel.FAIL, CalibrationLabel.PASS, reviewed = false)), report("a", c("1", CalibrationLabel.FAIL, CalibrationLabel.FAIL, reviewed = false)))
        assertEquals(RubricComparisonVerdict.IMPROVED_FALSE_APPROVALS, uncalibrated.verdict)
        assertFalse(uncalibrated.improvementClaimable)
        assertTrue(uncalibrated.render().contains("improvement NOT claimed: labels are not calibrated"))
    }

    @Test
    fun `a rise in false approvals is a regression whatever else improves`() {
        val before = report("b", c("1", CalibrationLabel.FAIL, CalibrationLabel.FAIL), c("2", CalibrationLabel.PASS, CalibrationLabel.FAIL), c("3", CalibrationLabel.PASS, CalibrationLabel.FAIL))
        val after = report("a", c("1", CalibrationLabel.FAIL, CalibrationLabel.PASS), c("2", CalibrationLabel.PASS, CalibrationLabel.PASS), c("3", CalibrationLabel.PASS, CalibrationLabel.PASS))
        val r = RubricComparator.compare(6, before, after)
        assertEquals(RubricComparisonVerdict.REGRESSION_IN_FALSE_APPROVALS, r.verdict)
        assertFalse(r.improvementClaimable)
        assertTrue(r.render().contains("Improvement NOT claimed"))
    }

    @Test
    fun `fewer false approvals through more invalid outputs is inconclusive`() {
        val before = report("b", c("1", CalibrationLabel.FAIL, CalibrationLabel.PASS), c("2", CalibrationLabel.PASS, CalibrationLabel.PASS))
        val after = report("a", c("1", CalibrationLabel.FAIL, null), c("2", CalibrationLabel.PASS, CalibrationLabel.PASS))
        assertEquals(RubricComparisonVerdict.INCONCLUSIVE_MORE_INVALID_OUTPUTS, RubricComparator.compare(6, before, after).verdict)
    }

    @Test
    fun `a difference below one example is flagged as noise`() {
        // 30 valid human-FAIL cases -> one flip changes the rate by 1/30, below 1/6 of the held-out size.
        val fails = (1..30).map { c("f$it", CalibrationLabel.FAIL, CalibrationLabel.FAIL) }
        val before = report("b", c("x", CalibrationLabel.FAIL, CalibrationLabel.PASS), *fails.toTypedArray())
        val after = report("a", c("x", CalibrationLabel.FAIL, CalibrationLabel.FAIL), *fails.toTypedArray())
        val r = RubricComparator.compare(6, before, after)
        assertTrue(r.falseApprovals.noise)
        assertEquals(RubricComparisonVerdict.WITHIN_NOISE, r.verdict)
        assertFalse(r.improvementClaimable)
    }

    @Test
    fun `identical behaviour reports no change`() {
        val r = compare(FakeJudge { _, id -> humanOf(id) })
        assertEquals(RubricComparisonVerdict.NO_CHANGE_IN_FALSE_APPROVALS, r.verdict)
        assertTrue(r.tradeoffs.isEmpty())
        assertTrue(r.render().contains("one example ="))
    }

    @Test
    fun `end to end a judge that approves everything under v9 is a regression and the render carries no content`() {
        val examples = ids()
        val r = compare(FakeJudge { version, id -> if (version == v9.version) JudgeLabel.PASS else humanOf(id) })
        val humanFails = examples.count { it.label == CalibrationLabel.FAIL }
        assertEquals(humanFails, r.falseApprovals.after.numerator)
        if (humanFails > 0) assertEquals(RubricComparisonVerdict.REGRESSION_IN_FALSE_APPROVALS, r.verdict)
        val text = r.render()
        assertTrue(examples.none { text.contains(it.originalSummary) || text.contains(it.agentOutput) })
    }
}
