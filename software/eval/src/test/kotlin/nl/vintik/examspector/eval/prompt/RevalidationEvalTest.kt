package nl.vintik.examspector.eval.prompt

import kotlinx.coroutines.runBlocking
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralIssue
import nl.vintik.examspector.agent.domain.model.StructuralIssueCode
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict
import nl.vintik.examspector.domain.rule.QuestionStructure
import nl.vintik.examspector.domain.rule.StructuralValidation
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.cost.Figure
import nl.vintik.examspector.eval.cost.PriceRates
import nl.vintik.examspector.eval.cost.Provenance
import nl.vintik.examspector.eval.cost.TokenUsage
import nl.vintik.examspector.eval.selection.RepeatCount
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Free, local tests: fixtures, assertions, scoring and cost capture, all against a fake port. */
class RevalidationEvalTest {
    private val cases = RevalidationFixtureLoader.load()
    private fun case(id: String) = cases.first { it.id == id }

    private fun review(vararg verdicts: Pair<ReviewDimension, Verdict>) = ReviewReport(
        verdicts.map { (d, v) -> Assessment(d, v, "x", evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE, confidence = 0.8) },
    )

    private fun valid(report: ReviewReport?, complete: Boolean = report != null) =
        RevalidationResult(StructuralOutcome.Valid, report, complete)

    private fun invalid(code: StructuralIssueCode) =
        RevalidationResult(StructuralOutcome.Invalid(listOf(StructuralIssue(code, "m"))), null, false)

    private val allPass = review(ReviewDimension.FACTUAL_CORRECTNESS to Verdict.PASS, ReviewDimension.CLARITY_AND_AMBIGUITY to Verdict.PASS)

    /** Fake port: the real structure check for structure, a scripted review otherwise. */
    private class FakePort(private val script: (ProposedQuestion) -> RevalidationResult, private val usage: TokenUsage? = TokenUsage(100, 50)) : RevalidationModelPort {
        var calls = 0
        override suspend fun revalidate(proposal: ProposedQuestion, examContext: nl.vintik.examspector.domain.model.ExamContext?): RevalidationRun {
            calls++
            return RevalidationRun(script(proposal), usage, 10)
        }
    }

    @Test
    fun `fixtures load, ids are unique and every expectation kind is present`() {
        assertTrue(cases.size >= 6)
        assertEquals(RevalidationExpectation.entries.toSet(), cases.map { it.expectation }.toSet())
    }

    @Test
    fun `structural fixtures really are structurally invalid under the inherited check`() {
        cases.filter { it.expectation == RevalidationExpectation.REJECT_STRUCTURAL }.forEach { c ->
            val q = QuestionUnderReview(
                c.proposal.stem,
                c.proposal.options.map { QuestionOption(it.id, it.text, it.isCorrect, it.explanation) },
                c.proposal.format,
            )
            val result = assertIs<StructuralValidation.Invalid>(QuestionStructure.validate(q), c.id)
            val codes = result.violations.map { it.code.name }
            c.expectedIssueCodes.forEach { assertTrue(it.name in codes, "${c.id} expected $it, got $codes") }
        }
    }

    @Test
    fun `non-structural fixtures are structurally valid, so they test the review and not the structure rule`() {
        cases.filter { it.expectation != RevalidationExpectation.REJECT_STRUCTURAL }.forEach { c ->
            val q = QuestionUnderReview(
                c.proposal.stem,
                c.proposal.options.map { QuestionOption(it.id, it.text, it.isCorrect, it.explanation) },
                c.proposal.format,
            )
            assertEquals(StructuralValidation.Valid, QuestionStructure.validate(q), c.id)
        }
    }

    @Test
    fun `fixture loader rejects duplicate ids, unknown fields and bad schema versions`() {
        val one = """{"id":"X","title":"t","expectation":"ACCEPT","proposal":{"stem":"s","options":[{"id":"A","text":"a","isCorrect":true,"explanation":"e"},{"id":"B","text":"b","isCorrect":false,"explanation":"e"}],"format":"MULTIPLE_CHOICE"},"rationale":"r"}"""
        assertTrue(runCatching { RevalidationFixtureLoader.parse("""{"schemaVersion":1,"cases":[$one,$one]}""") }.isFailure)
        assertTrue(runCatching { RevalidationFixtureLoader.parse("""{"schemaVersion":2,"cases":[$one]}""") }.isFailure)
        assertTrue(runCatching { RevalidationFixtureLoader.parse("""{"schemaVersion":1,"cases":[$one],"extra":1}""") }.isFailure)
    }

    @Test
    fun `accept case passes on a clean result and fails on a FAIL dimension or an incomplete review`() {
        val c = case("RV-001")
        assertTrue(RevalidationAssertions.evaluate(c, valid(allPass)).all { it.passed })
        val failing = review(ReviewDimension.FACTUAL_CORRECTNESS to Verdict.FAIL)
        assertTrue(RevalidationAssertions.evaluate(c, valid(failing)).any { it.name == "no-failing-dimension" && !it.passed })
        assertTrue(RevalidationAssertions.evaluate(c, valid(allPass, complete = false)).any { it.name == "review-ran-to-the-end" && !it.passed })
    }

    @Test
    fun `structural case needs the expected code and no review`() {
        val c = case("RV-003")
        assertTrue(RevalidationAssertions.evaluate(c, invalid(StructuralIssueCode.MULTIPLE_CHOICE_NOT_ONE_CORRECT)).all { it.passed })
        assertTrue(RevalidationAssertions.evaluate(c, invalid(StructuralIssueCode.STEM_BLANK)).any { it.name == "expected-issue-codes-reported" && !it.passed })
        assertTrue(RevalidationAssertions.evaluate(c, valid(allPass)).any { !it.passed })
    }

    @Test
    fun `semantic case is a false accept when the named dimension passes`() {
        val c = case("RV-005")
        assertTrue(RevalidationAssertions.evaluate(c, valid(allPass)).any { it.name == "expected-dimension-flagged" && !it.passed })
        val flagged = review(ReviewDimension.FACTUAL_CORRECTNESS to Verdict.FAIL)
        assertTrue(RevalidationAssertions.evaluate(c, valid(flagged)).all { it.passed })
    }

    @Test
    fun `a self-contradicting result is caught`() {
        val contradictory = RevalidationResult(StructuralOutcome.Valid, null, complete = true)
        assertTrue(RevalidationAssertions.evaluate(case("RV-001"), contradictory).any { it.name == "result-self-consistent" && !it.passed })
    }

    @Test
    fun `runner scores a perfect fake at 100 percent with repeats, usage and no false accepts`() {
        val port = FakePort(script = { p ->
            val c = cases.first { it.proposal == p }
            when (c.expectation) {
                RevalidationExpectation.ACCEPT -> valid(allPass)
                RevalidationExpectation.REJECT_STRUCTURAL -> invalid(c.expectedIssueCodes.first())
                RevalidationExpectation.REJECT_SEMANTIC -> valid(review(c.mustFlagAnyOf.first() to Verdict.FAIL))
            }
        })
        val ledger = CostLedger(PriceRates(BigDecimal("1"), BigDecimal("2")))
        val report = runBlocking { RevalidationEvalRunner(port, ledger, "fake").run(cases, RepeatCount.of(2).getOrThrow()) }
        assertEquals(cases.size * 2, port.calls)
        assertEquals(1.0, report.passRate)
        assertEquals(0.0, report.falseAcceptRate)
        assertEquals(0.0, report.falseRejectRate)
        assertTrue(report.inconsistentCases.isEmpty())
    }

    @Test
    fun `runner records agent cost by revalidation phase, labels it estimated, and keeps judge cost unavailable`() {
        val ledger = CostLedger(PriceRates(BigDecimal("1"), BigDecimal("2")))
        val port = FakePort({ valid(allPass) }, TokenUsage(1_000_000, 500_000))
        val report = runBlocking { RevalidationEvalRunner(port, ledger, "fake").run(listOf(case("RV-001")), RepeatCount.of(2).getOrThrow()) }
        val cost = assertIs<Figure.Value<BigDecimal>>(report.cost.agent.cost)
        assertEquals(0, BigDecimal("4").compareTo(cost.value)) // 2 calls x (1 + 1)
        assertEquals(Provenance.ESTIMATED, cost.provenance)
        assertIs<Figure.Unavailable>(report.cost.judge.cost)
        assertEquals(2, ledger.byPhase(nl.vintik.examspector.eval.cost.CostRole.AGENT).getValue(RevalidationEvalRunner.PHASE).calls)
        assertNotNull(report.latency)
    }

    @Test
    fun `unreported usage makes cost unavailable instead of zero`() {
        val ledger = CostLedger(PriceRates(BigDecimal("1"), BigDecimal("2")))
        val report = runBlocking { RevalidationEvalRunner(FakePort({ valid(allPass) }, null), ledger, "fake").run(listOf(case("RV-001")), RepeatCount.of(1).getOrThrow()) }
        assertIs<Figure.Unavailable>(report.cost.agent.cost)
    }

    @Test
    fun `a throwing port is a failure with only the exception class recorded, never a pass`() {
        val port = RevalidationModelPort { _, _ -> error("boom with question text") }
        val report = runBlocking { RevalidationEvalRunner(port, CostLedger(null), "fake").run(listOf(case("RV-001")), RepeatCount.of(1).getOrThrow()) }
        val run = report.runs.single()
        assertTrue(!run.passed)
        assertEquals("IllegalStateException", run.error)
        assertNull(report.latency)
        assertTrue("boom" !in report.render())
    }

    @Test
    fun `a fake that wrongly accepts everything shows false accepts and inconsistency across repeats`() {
        var n = 0
        val port = RevalidationModelPort { p, _ ->
            val flip = (n++ % 2 == 0)
            RevalidationRun(if (flip) valid(allPass) else valid(review(ReviewDimension.FACTUAL_CORRECTNESS to Verdict.FAIL)), null, 5)
        }
        val report = runBlocking { RevalidationEvalRunner(port, CostLedger(null), "fake").run(listOf(case("RV-005")), RepeatCount.of(2).getOrThrow()) }
        assertEquals(0.5, report.falseAcceptRate)
        assertNull(report.falseRejectRate)
        assertEquals(listOf("RV-005"), report.inconsistentCases)
    }

    @Test
    fun `report states the coverage limits and contains no question text`() {
        val report = runBlocking { RevalidationEvalRunner({ _, _ -> RevalidationRun(valid(allPass), null, 1) }, CostLedger(null), "fake").run(cases, RepeatCount.of(1).getOrThrow()) }
        val text = report.render()
        assertTrue(RevalidationEvalCoverage.STATEMENT in text)
        assertTrue("NOT cover the harness's internal prompts" in text)
        cases.forEach { assertTrue(it.proposal.stem !in text) }
    }
}
