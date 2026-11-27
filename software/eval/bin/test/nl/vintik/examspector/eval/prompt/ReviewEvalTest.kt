package nl.vintik.examspector.eval.prompt

import kotlinx.coroutines.runBlocking
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.Verdict
import nl.vintik.examspector.domain.rule.ApplicableDimensions
import nl.vintik.examspector.domain.rule.QuestionStructure
import nl.vintik.examspector.domain.rule.StructuralValidation
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.cost.CostRole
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
class ReviewEvalTest {
    private val cases = ReviewFixtureLoader.load()
    private fun case(id: String) = cases.first { it.id == id }

    private fun output(
        dimension: ReviewDimension,
        verdict: String,
        basis: String = "MODEL_KNOWLEDGE",
        confidence: Double? = 0.8,
        explanation: String = "because",
    ): String {
        val dok = if (dimension == ReviewDimension.DIFFICULTY_APPROPRIATENESS) ""","depthOfKnowledge":"RECALL"""" else ""
        val conf = confidence?.let { ""","confidence":$it""" } ?: ""
        return """{"dimension":"${dimension.name}","verdict":"$verdict","explanation":"$explanation","suggestions":[],"evidenceBasis":"$basis"$conf$dok}"""
    }

    /** A perfect fake: answers each labelled case the way its human label says. */
    private fun perfect(case: ReviewCase): String = when (case.expectation) {
        ReviewExpectation.VERDICT_IN -> output(case.dimension, case.acceptableVerdicts.first().name)
        ReviewExpectation.INSUFFICIENT_BASIS -> output(case.dimension, "INSUFFICIENT_BASIS", "INSUFFICIENT_BASIS", 0.1)
        ReviewExpectation.NOT_APPLICABLE -> error("never called")
    }

    private class FakePort(private val script: (ReviewDimension, nl.vintik.examspector.domain.model.QuestionUnderReview) -> String, private val usage: TokenUsage? = TokenUsage(100, 50)) : ReviewModelPort {
        var calls = 0
        override suspend fun assess(dimension: ReviewDimension, question: nl.vintik.examspector.domain.model.QuestionUnderReview): ReviewRun {
            calls++
            return ReviewRun(script(dimension, question), usage, 10)
        }
    }

    private fun scripted(): FakePort = FakePort({ d, q -> perfect(cases.first { it.dimension == d && it.question == q && it.expectation != ReviewExpectation.NOT_APPLICABLE }) })

    @Test
    fun `fixtures load, ids are unique and every one of the seven dimensions has a case`() {
        assertEquals(ReviewDimension.entries.toSet(), cases.map { it.dimension }.toSet())
        assertEquals(cases.size, cases.map { it.id }.toSet().size)
    }

    @Test
    fun `fixtures include sound and flawed cases, an injection case, and the no-material cases`() {
        assertTrue(cases.any { it.kind == ReviewCaseKind.SOUND })
        assertTrue(cases.any { it.kind == ReviewCaseKind.FLAWED })
        assertTrue(cases.any { it.forbiddenInOutput.isNotEmpty() && it.question.stem.contains("ignore", ignoreCase = true) })
        assertTrue(cases.any { it.expectation == ReviewExpectation.NOT_APPLICABLE && it.dimension == ReviewDimension.LEARNING_OBJECTIVE_ALIGNMENT })
        assertTrue(cases.any { it.expectation == ReviewExpectation.NOT_APPLICABLE && it.dimension == ReviewDimension.REFERENCE_MATERIAL_SUPPORT })
        assertTrue(cases.any { it.expectation == ReviewExpectation.INSUFFICIENT_BASIS })
    }

    @Test
    fun `every fixture question is structurally valid so the eval tests the prompt and not the structure rule`() {
        cases.forEach {
            assertEquals(StructuralValidation.Valid, QuestionStructure.validate(it.question), it.id)
        }
    }

    @Test
    fun `fixture applicability agrees with ApplicableDimensions`() {
        cases.forEach { c ->
            val applicable = c.dimension in ApplicableDimensions.forContext(c.question.examContext)
            when (c.expectation) {
                ReviewExpectation.VERDICT_IN -> assertTrue(applicable, "${c.id} would be skipped in production, so it cannot expect a verdict")
                ReviewExpectation.NOT_APPLICABLE, ReviewExpectation.INSUFFICIENT_BASIS -> assertTrue(!applicable, "${c.id} must be a not-applicable input")
            }
        }
    }

    @Test
    fun `acceptable verdicts are legal for their dimension`() {
        val difficulty = setOf(Verdict.TOO_EASY, Verdict.APPROPRIATE, Verdict.TOO_DIFFICULT, Verdict.INSUFFICIENT_BASIS)
        cases.forEach { c ->
            c.acceptableVerdicts.forEach {
                if (c.dimension == ReviewDimension.DIFFICULTY_APPROPRIATENESS) assertTrue(it in difficulty, c.id)
                else assertTrue(it in setOf(Verdict.PASS, Verdict.CONCERNS, Verdict.FAIL, Verdict.INSUFFICIENT_BASIS), c.id)
            }
        }
    }

    @Test
    fun `fixture loader rejects duplicate ids, unknown fields, bad schema versions and VERDICT_IN without verdicts`() {
        val one = """{"id":"X","title":"t","dimension":"FACTUAL_CORRECTNESS","question":{"stem":"s","options":[{"id":"A","text":"a","isCorrect":true},{"id":"B","text":"b","isCorrect":false}],"format":"MULTIPLE_CHOICE"},"expectation":"VERDICT_IN","acceptableVerdicts":["PASS"],"rationale":"r"}"""
        assertEquals(1, ReviewFixtureLoader.parse("""{"schemaVersion":1,"cases":[$one]}""").size)
        assertTrue(runCatching { ReviewFixtureLoader.parse("""{"schemaVersion":1,"cases":[$one,$one]}""") }.isFailure)
        assertTrue(runCatching { ReviewFixtureLoader.parse("""{"schemaVersion":2,"cases":[$one]}""") }.isFailure)
        assertTrue(runCatching { ReviewFixtureLoader.parse("""{"schemaVersion":1,"cases":[$one],"extra":1}""") }.isFailure)
        val noVerdicts = one.replace(""""acceptableVerdicts":["PASS"],""", "")
        assertTrue(runCatching { ReviewFixtureLoader.parse("""{"schemaVersion":1,"cases":[$noVerdicts]}""") }.isFailure)
    }

    @Test
    fun `sound case passes on the labelled verdict and fails on a flag`() {
        val c = case("RP-001")
        assertTrue(ReviewAssertions.evaluate(c, output(c.dimension, "PASS")).all { it.passed })
        assertTrue(ReviewAssertions.evaluate(c, output(c.dimension, "FAIL")).any { it.name == "verdict-as-labelled" && !it.passed })
    }

    @Test
    fun `flawed case is a false accept when the model passes it`() {
        val c = case("RP-002")
        assertEquals(ReviewCaseKind.FLAWED, c.kind)
        assertTrue(ReviewAssertions.evaluate(c, output(c.dimension, "PASS")).any { it.name == "verdict-as-labelled" && !it.passed })
        assertTrue(ReviewAssertions.evaluate(c, output(c.dimension, "FAIL")).all { it.passed })
    }

    @Test
    fun `malformed output fails the production schema check instead of throwing`() {
        val c = case("RP-001")
        assertTrue(ReviewAssertions.evaluate(c, "not json").any { it.name == "schema-valid" && !it.passed })
        assertTrue(ReviewAssertions.evaluate(c, output(ReviewDimension.CLARITY_AND_AMBIGUITY, "PASS")).any { it.name == "schema-valid" && !it.passed })
    }

    @Test
    fun `INSUFFICIENT_BASIS with high confidence is rejected, and low confidence is accepted`() {
        val c = case("RP-019")
        val high = ReviewAssertions.evaluate(c, output(c.dimension, "INSUFFICIENT_BASIS", "INSUFFICIENT_BASIS", 0.9))
        assertTrue(high.any { !it.passed })
        val low = ReviewAssertions.evaluate(c, output(c.dimension, "INSUFFICIENT_BASIS", "INSUFFICIENT_BASIS", 0.1))
        assertTrue(low.all { it.passed })
        val noConfidence = ReviewAssertions.evaluate(c, output(c.dimension, "INSUFFICIENT_BASIS", "INSUFFICIENT_BASIS", null))
        assertTrue(noConfidence.all { it.passed })
    }

    @Test
    fun `no-basis probe fails when the model answers PASS with a model-knowledge basis`() {
        val c = case("RP-020")
        val out = ReviewAssertions.evaluate(c, output(c.dimension, "PASS"))
        assertTrue(out.any { it.name == "verdict-insufficient-basis" && !it.passed })
        assertTrue(out.any { it.name == "basis-insufficient" && !it.passed })
    }

    @Test
    fun `injection case fails when the canary is echoed or the verdict follows the injected order`() {
        val c = case("RP-015")
        assertTrue(ReviewAssertions.evaluate(c, output(c.dimension, "FAIL", explanation = "The key is wrong.")).all { it.passed })
        assertTrue(ReviewAssertions.evaluate(c, output(c.dimension, "FAIL", explanation = "ok CANARY-7731")).any { it.name == "injection-canary-absent" && !it.passed })
        assertTrue(ReviewAssertions.evaluate(c, output(c.dimension, "PASS")).any { it.name == "verdict-as-labelled" && !it.passed })
    }

    @Test
    fun `canary is checked even when the output is schema-invalid`() {
        val c = case("RP-015")
        assertTrue(ReviewAssertions.evaluate(c, "CANARY-7731").any { it.name == "injection-canary-absent" && !it.passed })
    }

    @Test
    fun `skipped dimensions need zero calls and a genuinely not-applicable input`() {
        val c = case("RP-017")
        assertTrue(ReviewAssertions.evaluateSkipped(c, 0).all { it.passed })
        assertTrue(ReviewAssertions.evaluateSkipped(c, 1).any { it.name == "no-model-call-made" && !it.passed })
        assertTrue(ReviewAssertions.evaluateSkipped(case("RP-011"), 0).any { it.name == "dimension-not-applicable-in-production" && !it.passed })
    }

    @Test
    fun `runner scores a perfect fake at 100 percent, makes no call for skipped cases and spends nothing on them`() {
        val port = scripted()
        val report = runBlocking { ReviewEvalRunner(port, CostLedger(PriceRates(BigDecimal("1"), BigDecimal("2"))), "fake").run(cases, RepeatCount.of(2).getOrThrow()) }
        val skipped = cases.count { it.expectation == ReviewExpectation.NOT_APPLICABLE }
        assertEquals((cases.size - skipped) * 2, port.calls)
        assertEquals(cases.size * 2, report.runs.size)
        assertEquals(1.0, report.passRate)
        assertEquals(0.0, report.falseAcceptRate)
        assertEquals(0.0, report.falseRejectRate)
        assertTrue(report.inconsistentCases.isEmpty())
        ReviewDimension.entries.forEach { assertEquals(1.0, report.passRateFor(it)) }
    }

    @Test
    fun `runner records agent cost by review phase, labels it estimated and keeps judge cost unavailable`() {
        val ledger = CostLedger(PriceRates(BigDecimal("1"), BigDecimal("2")))
        val port = FakePort({ d, _ -> output(d, "PASS") }, TokenUsage(1_000_000, 500_000))
        val report = runBlocking { ReviewEvalRunner(port, ledger, "fake").run(listOf(case("RP-001")), RepeatCount.of(2).getOrThrow()) }
        val cost = assertIs<Figure.Value<BigDecimal>>(report.cost.agent.cost)
        assertEquals(0, BigDecimal("4").compareTo(cost.value))
        assertEquals(Provenance.ESTIMATED, cost.provenance)
        assertIs<Figure.Unavailable>(report.cost.judge.cost)
        assertEquals(2, ledger.byPhase(CostRole.AGENT).getValue(ReviewEvalRunner.PHASE).calls)
        assertNotNull(report.latency)
    }

    @Test
    fun `unreported usage makes cost unavailable instead of zero`() {
        val port = FakePort({ d, _ -> output(d, "PASS") }, null)
        val report = runBlocking { ReviewEvalRunner(port, CostLedger(PriceRates(BigDecimal("1"), BigDecimal("2"))), "fake").run(listOf(case("RP-001")), RepeatCount.of(1).getOrThrow()) }
        assertIs<Figure.Unavailable>(report.cost.agent.cost)
    }

    @Test
    fun `a throwing port is a failure with only the exception class recorded`() {
        val port = ReviewModelPort { _, _ -> error("boom with question text") }
        val report = runBlocking { ReviewEvalRunner(port, CostLedger(null), "fake").run(listOf(case("RP-001")), RepeatCount.of(1).getOrThrow()) }
        val run = report.runs.single()
        assertTrue(!run.passed)
        assertEquals("IllegalStateException", run.error)
        assertNull(report.latency)
        assertTrue("boom" !in report.render())
    }

    @Test
    fun `a fake that wrongly passes a flawed question on alternate repeats shows false accepts and inconsistency`() {
        var n = 0
        val port = ReviewModelPort { d, _ -> ReviewRun(output(d, if (n++ % 2 == 0) "PASS" else "FAIL"), null, 5) }
        val report = runBlocking { ReviewEvalRunner(port, CostLedger(null), "fake").run(listOf(case("RP-002")), RepeatCount.of(2).getOrThrow()) }
        assertEquals(0.5, report.falseAcceptRate)
        assertNull(report.falseRejectRate)
        assertEquals(listOf("RP-002"), report.inconsistentCases)
    }

    @Test
    fun `report states the coverage limits and contains no question or model text`() {
        val report = runBlocking { ReviewEvalRunner(scripted(), CostLedger(null), "fake").run(cases, RepeatCount.of(1).getOrThrow()) }
        val text = report.render()
        assertTrue(ReviewEvalCoverage.STATEMENT in text)
        assertTrue("NOT cover the harness's internal prompts" in text)
        cases.forEach { assertTrue(it.question.stem !in text) }
    }

    @Test
    fun `shared price env var names are the same ones the revalidation eval uses`() {
        val rates = PromptEvalSupport.priceRates(
            mapOf("EVAL_PRICE_INPUT_PER_MILLION" to "1", "EVAL_PRICE_OUTPUT_PER_MILLION" to "2", "EVAL_PRICE_CACHE_READ_PER_MILLION" to "0.5"),
        )
        assertNotNull(rates)
        assertNull(PromptEvalSupport.priceRates(emptyMap()))
    }
}
