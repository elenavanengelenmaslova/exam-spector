package nl.vintik.examspector.eval.calibration

import nl.vintik.examspector.eval.calibration.CriterionFixtures.AMR
import nl.vintik.examspector.eval.calibration.CriterionFixtures.example
import nl.vintik.examspector.eval.calibration.CriterionFixtures.v2
import nl.vintik.examspector.eval.calibration.CriterionFixtures.v3
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.judge.JudgeCriterionLabel
import nl.vintik.examspector.eval.judge.JudgeCriterionLabel.BORDERLINE
import nl.vintik.examspector.eval.judge.JudgeCriterionLabel.FAIL
import nl.vintik.examspector.eval.judge.JudgeCriterionLabel.PASS
import nl.vintik.examspector.eval.judge.JudgeFailureReason
import nl.vintik.examspector.eval.judge.JudgeRubricException
import nl.vintik.examspector.eval.judge.JudgeRubricLoader
import nl.vintik.examspector.eval.judge.JudgeVerdict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Per-criterion rubric comparison (v2 versus v3) on the held-out set. Local, zero model cost: fake judges only. */
class RubricComparisonTest {
    /** Held-out examples: every one labelled FAIL on CLEAR_AND_UNAMBIGUOUS, so a judge PASS there is a false pass. */
    private val heldOutExamples = listOf(
        example("CAL2-001", question = "CQ-01", overrides = mapOf("CLEAR_AND_UNAMBIGUOUS" to FAIL)),
        example("CAL2-002", question = "CQ-02", overrides = mapOf("CLEAR_AND_UNAMBIGUOUS" to FAIL)),
        example("CAL2-003", question = "CQ-03", chunks = listOf("c1" to "Placeholder chunk one text"), overrides = mapOf("CLEAR_AND_UNAMBIGUOUS" to FAIL)),
    )

    private fun humanOf(id: String) = heldOutExamples.first { it.id == id }.labels

    /** v2 cannot say NOT_APPLICABLE, so its answers replace NOT_APPLICABLE with BORDERLINE (what v2 asks for). */
    private fun asV2(labels: Map<String, JudgeCriterionLabel>) =
        labels.mapValues { if (it.value == JudgeCriterionLabel.NOT_APPLICABLE) BORDERLINE else it.value }

    private fun compare(judge: FakeCriterionJudge) =
        RubricComparisonRunner(judge, CostLedger(null)).compareOnHeldOutOnce(HeldOutSet(heldOutExamples), v2, v3)

    @Test
    fun `both rubrics are measured over a single held-out read and a second comparison throws`() {
        val judge = FakeCriterionJudge { version, id -> if (version == v2.version) asV2(humanOf(id)) else humanOf(id) }
        val set = HeldOutSet(heldOutExamples)
        val runner = RubricComparisonRunner(judge, CostLedger(null))
        val result = runner.compareOnHeldOutOnce(set, v2, v3)
        assertEquals(3, result.heldOutSize)
        assertEquals(6, judge.seen.size)
        assertEquals(judge.seen.filter { it.first == v2.version }.map { it.second }, judge.seen.filter { it.first == v3.version }.map { it.second })
        assertFailsWith<IllegalStateException> { runner.compareOnHeldOutOnce(set, v2, v3) }
        assertFailsWith<IllegalStateException> { AgreementRunner(judge, v3, CostLedger(null)).runHeldOutOnce(set) }
    }

    @Test
    fun `the same rubric version twice and an unrecorded rubric are refused`() {
        assertFailsWith<IllegalArgumentException> {
            RubricComparisonRunner(FakeCriterionJudge { _, id -> humanOf(id) }, CostLedger(null)).compareOnHeldOutOnce(HeldOutSet(heldOutExamples), v3, v3)
        }
        assertFailsWith<JudgeRubricException> { JudgeRubricLoader.load("v8") }
    }

    @Test
    fun `overall and per-criterion false-pass deltas are reported, and v3 fixing them is an improvement only on owner-reviewed labels`() {
        // v2 judge passes CLEAR_AND_UNAMBIGUOUS everywhere (3 false passes there and overall); v3 agrees with the labels.
        val judge = FakeCriterionJudge { version, id ->
            if (version == v2.version) asV2(humanOf(id)) + ("CLEAR_AND_UNAMBIGUOUS" to PASS) else humanOf(id)
        }
        val r = compare(judge)
        val clear = checkNotNull(r.criterion("CLEAR_AND_UNAMBIGUOUS"))
        assertEquals(Rate(3, 3), clear.falsePasses.before)
        assertEquals(Rate(0, 3), clear.falsePasses.after)
        assertEquals(-3, clear.falsePasses.exampleDelta)
        // Overall labels are FAIL; v2's overall is BORDERLINE (NOT_APPLICABLE -> BORDERLINE), never PASS, so no overall false pass.
        assertEquals(0, r.overallFalsePasses.exampleDelta)
        assertEquals(RubricComparisonVerdict.NO_CHANGE_IN_FALSE_PASSES, r.verdict)
        val amr = checkNotNull(r.criterion(AMR))
        assertEquals(2, amr.applicabilityMismatchesBefore) // v2 cannot say NOT_APPLICABLE
        assertEquals(0, amr.applicabilityMismatchesAfter)
        assertEquals(v3.criteria.map { it.id }, r.criteria.map { it.criterionId })
        val text = r.render()
        assertTrue(text.startsWith("NOT HUMAN-CALIBRATED: 0 of 3 examples owner-reviewed"))
        assertFalse(r.improvementClaimable)
        val clearLine = text.lines().dropWhile { it != "CLEAR_AND_UNAMBIGUOUS" }.drop(1).first()
        assertTrue(clearLine.startsWith("  false passes: ") && clearLine.contains("(3/3) -> ") && clearLine.endsWith("delta=-3 example(s)"), clearLine)
        assertFalse(text.contains("Placeholder"), "no question content in the render")
    }

    private fun report(version: String, vararg cases: CriterionAgreementCase) =
        CriterionAgreementCalculator.compute("t", version, listOf("A"), cases.toList())

    private fun c(id: String, label: JudgeCriterionLabel, judge: JudgeCriterionLabel?, reviewed: Boolean = true) = CriterionAgreementCase(
        id, mapOf("A" to label),
        judge?.let { CriterionJudgement.Judged(mapOf("A" to it), JudgeVerdict.aggregateLabels(listOf(it))) }
            ?: CriterionJudgement.Invalid(JudgeFailureReason.UNPARSEABLE_OUTPUT),
        reviewed,
    )

    @Test
    fun `fewer overall false passes is an improvement only on owner-reviewed labels, with trade-offs listed`() {
        val before = report("judge-rubric-v2", c("1", FAIL, PASS), c("2", PASS, PASS), c("3", PASS, PASS))
        val after = report("judge-rubric-v3", c("1", FAIL, FAIL), c("2", PASS, FAIL), c("3", PASS, PASS))
        val r = RubricComparator.compare(6, before, after)
        assertEquals(RubricComparisonVerdict.IMPROVED_FALSE_PASSES, r.verdict)
        assertTrue(r.improvementClaimable)
        assertEquals(-1, r.overallFalsePasses.exampleDelta)
        assertTrue(r.tradeoffs.any { it.contains("overall false fails rose") })
        assertTrue(r.render().contains("not netted"))
        val unreviewed = RubricComparator.compare(
            6,
            report("judge-rubric-v2", c("1", FAIL, PASS, reviewed = false)),
            report("judge-rubric-v3", c("1", FAIL, FAIL, reviewed = false)),
        )
        assertEquals(RubricComparisonVerdict.IMPROVED_FALSE_PASSES, unreviewed.verdict)
        assertFalse(unreviewed.improvementClaimable)
        assertTrue(unreviewed.render().contains("improvement NOT claimed: not every label is owner-reviewed"))
    }

    @Test
    fun `a rise in overall false passes is a regression, and a per-criterion rise is a listed trade-off`() {
        val before = report("judge-rubric-v2", c("1", FAIL, FAIL), c("2", BORDERLINE, BORDERLINE))
        val after = report("judge-rubric-v3", c("1", FAIL, PASS), c("2", BORDERLINE, PASS))
        val r = RubricComparator.compare(6, before, after)
        assertEquals(RubricComparisonVerdict.REGRESSION_IN_FALSE_PASSES, r.verdict)
        assertTrue(r.tradeoffs.any { it.startsWith("A: false passes rose by 2") })
        assertTrue(r.render().contains("Improvement NOT claimed"))
    }

    @Test
    fun `fewer false passes through more invalid outputs is inconclusive, and a sub-example change is noise`() {
        val before = report("b", c("1", FAIL, PASS), c("2", PASS, PASS))
        val after = report("a", c("1", FAIL, null), c("2", PASS, PASS))
        assertEquals(RubricComparisonVerdict.INCONCLUSIVE_MORE_INVALID_OUTPUTS, RubricComparator.compare(6, before, after).verdict)

        val fails = (1..30).map { c("f$it", FAIL, FAIL) }.toTypedArray()
        val r = RubricComparator.compare(6, report("b", c("x", FAIL, PASS), *fails), report("a", c("x", FAIL, FAIL), *fails))
        assertTrue(r.overallFalsePasses.noise)
        assertEquals(RubricComparisonVerdict.WITHIN_NOISE, r.verdict)
    }
}
