package nl.vintik.examspector.eval.calibration

import kotlinx.coroutines.runBlocking
import nl.vintik.examspector.eval.calibration.CriterionFixtures.AMR
import nl.vintik.examspector.eval.calibration.CriterionFixtures.example
import nl.vintik.examspector.eval.calibration.CriterionFixtures.v2
import nl.vintik.examspector.eval.calibration.CriterionFixtures.v3
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.cost.CostRole
import nl.vintik.examspector.eval.cost.Figure
import nl.vintik.examspector.eval.cost.PriceRates
import nl.vintik.examspector.eval.cost.Provenance
import nl.vintik.examspector.eval.cost.TokenUsage
import nl.vintik.examspector.eval.judge.JudgeCriterionLabel
import nl.vintik.examspector.eval.judge.JudgeCriterionLabel.BORDERLINE
import nl.vintik.examspector.eval.judge.JudgeCriterionLabel.FAIL
import nl.vintik.examspector.eval.judge.JudgeCriterionLabel.NOT_APPLICABLE
import nl.vintik.examspector.eval.judge.JudgeCriterionLabel.PASS
import nl.vintik.examspector.eval.judge.JudgeFailureReason
import nl.vintik.examspector.eval.judge.JudgeLabel
import nl.vintik.examspector.eval.judge.JudgeRubricLoader
import nl.vintik.examspector.eval.judge.JudgeVerdict
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Per-criterion agreement: the math on small fixed cases, the report status, and the runner. Local, fake judge. */
class CriterionAgreementTest {
    private val ids = listOf("A", "B")

    private fun judged(a: JudgeCriterionLabel, b: JudgeCriterionLabel) =
        CriterionJudgement.Judged(mapOf("A" to a, "B" to b), JudgeVerdict.aggregateLabels(listOf(a, b)))

    private fun case(id: String, a: JudgeCriterionLabel, b: JudgeCriterionLabel, judgement: CriterionJudgement, reviewed: Boolean = false, changed: Boolean = false) =
        CriterionAgreementCase(id, mapOf("A" to a, "B" to b), judgement, reviewed, changed)

    /**
     * Four valid cases and one invalid one, on criteria A and B:
     *   e1  label A=FAIL B=PASS           judge A=PASS B=PASS            A false pass; overall FAIL vs PASS false pass
     *   e2  label A=BORDERLINE B=PASS     judge A=PASS B=FAIL            A false pass, B false fail; overall BORDERLINE vs FAIL false fail
     *   e3  label A=PASS B=NOT_APPLICABLE judge A=PASS B=PASS            B applicability mismatch; overall agrees (PASS)
     *   e4  label A=FAIL B=BORDERLINE     judge A=FAIL B=NOT_APPLICABLE  B applicability mismatch; overall agrees (FAIL)
     *   e5  invalid judge output (reviewed)
     */
    private val fixed = listOf(
        case("e1", FAIL, PASS, judged(PASS, PASS), reviewed = true, changed = true),
        case("e2", BORDERLINE, PASS, judged(PASS, FAIL)),
        case("e3", PASS, NOT_APPLICABLE, judged(PASS, PASS), reviewed = true),
        case("e4", FAIL, BORDERLINE, judged(FAIL, NOT_APPLICABLE)),
        case("e5", PASS, PASS, CriterionJudgement.Invalid(JudgeFailureReason.UNPARSEABLE_OUTPUT), reviewed = true),
    )
    private val report = CriterionAgreementCalculator.compute("t", "judge-rubric-v3", ids, fixed, "openai.gpt-oss-120b-1:0")

    @Test
    fun `per-criterion agreement, false passes and false fails on fixed cases`() {
        val a = checkNotNull(report.criterion("A"))
        assertEquals(Rate(2, 4), a.agreement) // e3, e4
        assertEquals(Rate(2, 3), a.falsePasses) // e1, e2 of the three labelled FAIL or BORDERLINE (e1, e2, e4)
        assertEquals(Rate(0, 2), a.falseFails) // labelled PASS or BORDERLINE: e2, e3
        assertEquals(0, a.applicabilityMismatches)

        val b = checkNotNull(report.criterion("B"))
        assertEquals(Rate(1, 4), b.agreement) // e1 only
        assertEquals(Rate(0, 1), b.falsePasses) // labelled BORDERLINE: e4 (judge NOT_APPLICABLE is not a false pass)
        assertEquals(Rate(1, 3), b.falseFails) // e2 of e1, e2, e4
        assertEquals(1, b.judgeNotApplicableOnApplicable) // e4
        assertEquals(1, b.judgeApplicableOnNotApplicable) // e3
        assertEquals(1, b.confusion[NOT_APPLICABLE, PASS])
        assertEquals(1, b.confusion[BORDERLINE, NOT_APPLICABLE])
    }

    @Test
    fun `the overall label is derived from the criterion labels and compared with the judge overall`() {
        assertEquals(listOf(JudgeLabel.FAIL, JudgeLabel.BORDERLINE, JudgeLabel.PASS, JudgeLabel.FAIL, JudgeLabel.PASS), fixed.map { it.humanOverall })
        assertEquals(Rate(2, 4), report.overall.agreement)
        assertEquals(Rate(1, 3), report.overall.falsePasses) // e1: judge PASS, label FAIL
        assertEquals(Rate(1, 2), report.overall.falseFails) // e2: judge FAIL, label BORDERLINE (of e2, e3)
        assertEquals(1, report.overall.confusion[JudgeLabel.FAIL, JudgeLabel.PASS])
    }

    @Test
    fun `applicability mismatches are disagreements, never false passes or fails`() {
        val kinds = report.disagreements.associate { "${it.exampleId}/${it.scope}" to it.kind }
        assertEquals(CriterionDisagreementKind.APPLICABILITY_MISMATCH, kinds["e3/B"])
        assertEquals(CriterionDisagreementKind.APPLICABILITY_MISMATCH, kinds["e4/B"])
        assertEquals(CriterionDisagreementKind.FALSE_PASS, kinds["e1/A"])
        assertEquals(CriterionDisagreementKind.FALSE_PASS, kinds["e1/OVERALL"])
        assertEquals(CriterionDisagreementKind.FALSE_FAIL, kinds["e2/B"])
        assertEquals(CriterionDisagreementKind.FALSE_FAIL, kinds["e2/OVERALL"])
        assertEquals(CriterionDisagreementKind.FALSE_PASS, kinds["e2/A"])
        assertEquals(7, report.disagreements.size) // e1: OVERALL, A; e2: OVERALL, A, B; e3: B; e4: B
    }

    @Test
    fun `invalid outputs are counted apart and never as agreement`() {
        assertEquals(5, report.total)
        assertEquals(1, report.invalid)
        assertEquals(mapOf(JudgeFailureReason.UNPARSEABLE_OUTPUT to 1), report.invalidReasons)
        assertEquals(4, checkNotNull(report.criterion("A")).agreement.denominator)
    }

    @Test
    fun `agreement is split into owner-reviewed and not reviewed drafts`() {
        val reviewed = report.group(ReviewGroup.OWNER_REVIEWED)
        assertEquals(3, reviewed.examples) // e1, e3, e5
        assertEquals(1, reviewed.invalid) // e5
        assertEquals(1, reviewed.changedByReviewer) // e1
        assertEquals(Rate(1, 2), reviewed.overallAgreement) // e3 agrees, e1 does not
        assertEquals(Rate(1, 1), reviewed.overallFalsePasses) // e1
        assertEquals(Rate(2, 4), reviewed.criterionAgreement) // e1: B; e3: A
        val unreviewed = report.group(ReviewGroup.NOT_REVIEWED)
        assertEquals(2, unreviewed.examples) // e2, e4
        assertEquals(Rate(1, 2), unreviewed.overallAgreement) // e4
        assertEquals(Rate(1, 4), unreviewed.criterionAgreement) // e4: A
        assertEquals(Rate(1, 3), unreviewed.criterionFalsePasses) // e2 A of e2 A, e4 A, e4 B
    }

    @Test
    fun `status says NOT HUMAN-CALIBRATED while any example is unreviewed and never calls it calibrated`() {
        assertFalse(report.humanCalibrated)
        val status = "NOT HUMAN-CALIBRATED: 3 of 5 examples owner-reviewed; agreement is against assistant-drafted labels"
        assertEquals(status, report.statusLine())
        val text = report.render()
        assertTrue(text.startsWith(status))
        assertFalse(text.replace(status, "").contains("calibrated", ignoreCase = true), "no other mention of calibrated")

        val allReviewed = CriterionAgreementCalculator.compute("t", "judge-rubric-v3", ids, fixed.map { it.copy(ownerReviewed = true) })
        assertTrue(allReviewed.humanCalibrated)
        assertFalse(allReviewed.render().contains("NOT HUMAN-CALIBRATED"))
        val empty = CriterionAgreementCalculator.compute("t", "judge-rubric-v3", ids, emptyList())
        assertFalse(empty.humanCalibrated)
        assertTrue(empty.statusLine().startsWith("NOT HUMAN-CALIBRATED: 0 of 0"))
        assertTrue(empty.render().contains("unavailable (0 cases)"))
    }

    @Test
    fun `cases labelled on other criteria than the rubric's are refused`() {
        assertFailsWith<IllegalArgumentException> {
            CriterionAgreementCalculator.compute("t", "v", listOf("A"), listOf(case("e1", PASS, PASS, judged(PASS, PASS))))
        }
    }

    // ---- runner --------------------------------------------------------------------------------------

    private val examples = listOf(
        example("CAL2-001", question = "CQ-01", provenance = CriterionFixtures.owner()),
        example("CAL2-002", question = "CQ-02", overrides = mapOf("CLEAR_AND_UNAMBIGUOUS" to FAIL)),
        example("CAL2-003", question = "CQ-03", chunks = listOf("c1" to "Placeholder chunk one text"), overrides = mapOf("DIFFICULTY_JUSTIFIED" to BORDERLINE)),
    )

    private fun humanOf(id: String) = examples.first { it.id == id }.labels

    @Test
    fun `the runner judges every example, records judge usage under the JUDGE role and reports it`() {
        val ledger = CostLedger(PriceRates(BigDecimal("0.15"), BigDecimal("0.60")))
        val judge = FakeCriterionJudge { _, id -> humanOf(id) }
        val r = runBlocking { AgreementRunner(judge, v3, ledger).runTuning(TuningSet(examples)) }
        assertEquals(3, r.total)
        assertEquals(Rate(3, 3), r.overall.agreement)
        assertEquals(3, ledger.report().judge.calls)
        assertEquals(0, ledger.report().agent.calls)
        assertTrue(ledger.snapshot().all { it.role == CostRole.JUDGE && it.phase.name == "judge-calibration:judge-rubric-v3:tuning" })
        assertEquals(Figure.Value(TokenUsage(30, 15), Provenance.MEASURED), r.judgeUsage.tokens)
        assertIs<Figure.Value<BigDecimal>>(r.judgeUsage.cost)
        assertTrue(r.render().contains("calls=3"))
        assertEquals(listOf(emptyList(), emptyList(), listOf("c1")), judge.subjects.map { it.suppliedChunkIds })
    }

    @Test
    fun `NOT_APPLICABLE under a rubric that forbids it is an invalid output, not agreement`() {
        // The judge copies the labels, including ANSWER_MATCHES_REFERENCE=NOT_APPLICABLE, which v2 does not allow.
        val r = runBlocking { AgreementRunner(FakeCriterionJudge { _, id -> humanOf(id) }, v2, CostLedger(null)).runTuning(TuningSet(examples)) }
        assertEquals(2, r.invalid) // CAL2-001 and CAL2-002 carry NOT_APPLICABLE; CAL2-003 is BORDERLINE
        assertEquals(mapOf(JudgeFailureReason.NOT_APPLICABLE_NOT_ALLOWED to 2), r.invalidReasons)
        val fair = runBlocking {
            AgreementRunner(FakeCriterionJudge { _, id -> humanOf(id) + (AMR to BORDERLINE) }, v2, CostLedger(null)).runTuning(TuningSet(examples))
        }
        assertEquals(0, fair.invalid)
        assertEquals(2, checkNotNull(fair.criterion(AMR)).judgeApplicableOnNotApplicable)
    }

    @Test
    fun `a rubric that does not judge the labelled criteria is refused before any judge call`() {
        val judge = FakeCriterionJudge { _, id -> humanOf(id) }
        assertFailsWith<IllegalArgumentException> {
            runBlocking { AgreementRunner(judge, JudgeRubricLoader.load("v1").rubric, CostLedger(null)).runTuning(TuningSet(examples)) }
        }
        assertTrue(judge.seen.isEmpty())
    }

    @Test
    fun `the held-out set is measured exactly once`() {
        val heldOut = HeldOutSet(examples)
        val runner = AgreementRunner(FakeCriterionJudge { _, id -> humanOf(id) }, v3, CostLedger(null))
        assertEquals(3, runner.runHeldOutOnce(heldOut).total)
        assertFailsWith<IllegalStateException> { runner.runHeldOutOnce(heldOut) }
    }
}
