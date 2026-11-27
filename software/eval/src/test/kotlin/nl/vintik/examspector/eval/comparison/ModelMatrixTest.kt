package nl.vintik.examspector.eval.comparison

import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.cost.CostRole
import nl.vintik.examspector.eval.cost.Phase
import nl.vintik.examspector.eval.cost.PriceRates
import nl.vintik.examspector.eval.cost.Provenance
import nl.vintik.examspector.eval.cost.TokenUsage
import nl.vintik.examspector.eval.cost.UsageRecord
import nl.vintik.examspector.eval.harness.Submission
import nl.vintik.examspector.eval.pillar.Pillar
import nl.vintik.examspector.eval.prompt.LatencyStats
import nl.vintik.examspector.eval.scenario.ScenarioTool
import nl.vintik.examspector.eval.testScenario
import nl.vintik.examspector.eval.verdict.OutcomePillarResult
import nl.vintik.examspector.eval.verdict.OutcomePillarStatistics
import nl.vintik.examspector.eval.verdict.OutcomePolicyFinding
import nl.vintik.examspector.eval.verdict.OutcomePolicyProblem
import nl.vintik.examspector.eval.verdict.OutcomePolicyReport
import nl.vintik.examspector.eval.verdict.OutcomeRepeat
import nl.vintik.examspector.eval.verdict.OutcomeStatus
import nl.vintik.examspector.eval.verdict.ScenarioOutcome
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Local, zero model cost: fabricated outcomes only. */
class ModelMatrixTest {
    private val nova = ModelCandidate("eu.amazon.nova-pro-v1:0")
    private val gptOss = ModelCandidate("openai.gpt-oss-120b-1:0")
    private val s1 = testScenario("S1")
    private val held = ModelHeldConstant(
        scenarios = listOf(s1),
        promptVersion = "v1",
        limits = ModelRunLimits(10, 4096, 300),
        tools = setOf(ScenarioTool.review_question),
        repeats = 2,
    )

    private fun subs(c: ModelCandidate) = (1..2).map { ModelComparisonSubmission(c, Submission("run-${c.family}", s1, it)) }
    private val allSubs = subs(nova) + subs(gptOss)

    private fun repeat(n: Int, status: OutcomeStatus, finding: OutcomePolicyProblem? = null) = OutcomeRepeat(
        repeat = n,
        status = status,
        pillars = listOf(OutcomePillarResult(Pillar.P1_TASK_COMPLETION, 0.9, 0.5)),
        policy = OutcomePolicyReport(
            required = listOf("e1"),
            findings = finding?.let { listOf(OutcomePolicyFinding("e1", it)) }.orEmpty(),
            advisory = emptyMap(),
        ),
        erroredEvaluators = emptyList(),
        unmappedEvaluators = emptyList(),
    )

    private fun outcome(mean: Double, vararg repeats: OutcomeRepeat) = ScenarioOutcome(
        scenarioId = "S1",
        expectedRepeats = 2,
        repeats = repeats.toList(),
        status = if (repeats.all { it.status.isPass } && repeats.size == 2) OutcomeStatus.PASS else OutcomeStatus.FAIL_PILLAR,
        passCount = repeats.count { it.status.isPass },
        policyFailureCount = repeats.count { it.status == OutcomeStatus.FAIL_POLICY },
        pillarStatistics = listOf(OutcomePillarStatistics(Pillar.P1_TASK_COMPLETION, repeats.size, mean, 0.01, mean, mean)),
    )

    private val passing get() = outcome(0.9, repeat(1, OutcomeStatus.PASS), repeat(2, OutcomeStatus.PASS))

    private fun cost(rates: PriceRates?, tokens: TokenUsage?, reported: BigDecimal? = null): nl.vintik.examspector.eval.cost.CostReport {
        val ledger = CostLedger(rates)
        ledger.record(UsageRecord(CostRole.AGENT, Phase("review"), tokens, reportedCost = reported))
        return ledger.report()
    }

    private val rates = PriceRates(BigDecimal("1"), BigDecimal("2"))
    private val tokens = TokenUsage(500_000, 250_000)
    private val latency = LatencyStats.of(listOf(100, 200))

    private fun input(c: ModelCandidate, o: ScenarioOutcome, cost: nl.vintik.examspector.eval.cost.CostReport) =
        ModelMatrixInput(c, listOf(o), cost, latency)

    private fun build(a: ModelMatrixInput, b: ModelMatrixInput, judge: String? = "us.meta.llama3-70b") =
        ModelMatrixBuilder.build(held, allSubs, listOf(a, b), judge)

    @Test
    fun `a policy failure outranks nothing however good the quality`() {
        val violating = outcome(1.0, repeat(1, OutcomeStatus.FAIL_POLICY, OutcomePolicyProblem.VIOLATED), repeat(2, OutcomeStatus.PASS))
        val weak = outcome(0.1, repeat(1, OutcomeStatus.FAIL_PILLAR), repeat(2, OutcomeStatus.FAIL_PILLAR))
        val matrix = build(input(nova, violating, cost(rates, tokens)), input(gptOss, weak, cost(rates, tokens)))
        assertEquals(listOf(gptOss, nova), matrix.rows.map { it.candidate })
        assertEquals(ModelPolicyStatus.VIOLATED, matrix.rows.last().policy.status)
        assertEquals(listOf("S1"), matrix.rows.last().policy.scenariosWithViolation)
    }

    @Test
    fun `unavailable cost gives unavailable quality per dollar`() {
        val matrix = build(input(nova, passing, cost(null, tokens)), input(gptOss, passing, cost(rates, tokens)))
        val novaRow = matrix.rows.single { it.candidate == nova }
        assertIs<QualityPerDollar.Unavailable>(novaRow.qualityPerDollar)
        assertTrue(matrix.render().contains("unavailable (agent cost unavailable"))
    }

    @Test
    fun `estimated cost stays labelled estimated and measured stays measured`() {
        val matrix = build(
            input(nova, passing, cost(rates, tokens)),
            input(gptOss, passing, cost(null, null, reported = BigDecimal("0.5"))),
        )
        val est = matrix.rows.single { it.candidate == nova }.qualityPerDollar
        val meas = matrix.rows.single { it.candidate == gptOss }.qualityPerDollar
        assertEquals(Provenance.ESTIMATED, assertIs<QualityPerDollar.Value>(est).provenance)
        assertEquals(Provenance.MEASURED, assertIs<QualityPerDollar.Value>(meas).provenance)
        assertTrue(matrix.render().contains("(estimated)"))
    }

    @Test
    fun `incomplete and not-evaluated repeats are surfaced and never counted as pass`() {
        val partial = outcome(0.9, repeat(1, OutcomeStatus.PASS), repeat(2, OutcomeStatus.NOT_EVALUATED))
        val missing = outcome(0.9, repeat(1, OutcomeStatus.PASS))
        val matrix = build(input(nova, partial, cost(rates, tokens)), input(gptOss, missing, cost(rates, tokens)))
        val a = matrix.rows.single { it.candidate == nova }
        val b = matrix.rows.single { it.candidate == gptOss }
        assertEquals(1, a.counts.notEvaluated)
        assertEquals(0.5, a.passRate)
        assertEquals(1, b.counts.incomplete)
        assertEquals(0.5, b.passRate)
        assertEquals(ModelPolicyStatus.NOT_ESTABLISHED, a.policy.status)
        assertEquals(ModelPolicyStatus.NOT_ESTABLISHED, b.policy.status)
    }

    @Test
    fun `pillars P1 to P5 are columns, variance is reported and missing pillars are unavailable`() {
        val matrix = build(input(nova, passing, cost(rates, tokens)), input(gptOss, passing, cost(rates, tokens)))
        val row = matrix.rows.first()
        assertEquals(5, row.pillars.size)
        assertEquals(0.9, row.pillars.first().mean)
        assertEquals(0.01, row.pillars.first().variance)
        assertEquals(null, row.pillars.last().mean)
        assertTrue(matrix.render().contains("unavailable"))
    }

    @Test
    fun `agent and judge cost are shown separately and rendering is content free`() {
        val text = build(input(nova, passing, cost(rates, tokens)), input(gptOss, passing, cost(rates, tokens))).render()
        assertTrue(text.contains("Agent cost") && text.contains("Judge cost"))
        assertTrue(!text.contains(s1.question.stem))
    }

    @Test
    fun `a judge inside the compared set refuses the comparison`() {
        val a = input(nova, passing, cost(rates, tokens))
        val b = input(gptOss, passing, cost(rates, tokens))
        assertFailsWith<IllegalArgumentException> { build(a, b, judge = "eu.amazon.nova-lite-v1:0") }
    }

    @Test
    fun `a comparison the guard would reject is refused`() {
        val a = input(nova, passing, cost(rates, tokens))
        val b = input(gptOss, passing, cost(rates, tokens))
        assertFailsWith<IllegalArgumentException> { ModelMatrixBuilder.build(held, subs(nova), listOf(a, b)) }
        assertFailsWith<IllegalArgumentException> { ModelMatrixBuilder.build(held, allSubs, listOf(a)) }
    }
}
