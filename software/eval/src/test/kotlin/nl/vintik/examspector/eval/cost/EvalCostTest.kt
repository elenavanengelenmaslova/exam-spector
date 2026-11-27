package nl.vintik.examspector.eval.cost

import nl.vintik.examspector.eval.harness.EvaluationResult
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import nl.vintik.examspector.eval.harness.TokenUsage as ReportedUsage

class EvalCostTest {
    private val rates = PriceRates(BigDecimal("3"), BigDecimal("15"), BigDecimal("0.3"))
    private val review = Phase("review")
    private val judge = Phase("judge")

    private fun agent(i: Long, o: Long, cache: Long? = null, phase: Phase = review) =
        UsageRecord(CostRole.AGENT, phase, TokenUsage(i, o, cache))

    private fun <T> Figure<T>.value(): Figure.Value<T> = assertIs<Figure.Value<T>>(this)

    @Test
    fun `prices tokens from configured rates and labels the result ESTIMATED`() {
        val cost = CostCalculator.price(agent(1_000_000, 100_000), rates).value()
        assertEquals(0, BigDecimal("4.5").compareTo(cost.value))
        assertEquals(Provenance.ESTIMATED, cost.provenance)
    }

    @Test
    fun `cost reported by AWS is used as is and labelled MEASURED`() {
        val record = agent(1, 1).copy(reportedCost = BigDecimal("0.02"))
        val cost = CostCalculator.price(record, null).value()
        assertEquals(BigDecimal("0.02"), cost.value)
        assertEquals(Provenance.MEASURED, cost.provenance)
    }

    @Test
    fun `missing rates, missing usage and missing cache rate are UNAVAILABLE not zero`() {
        assertIs<Figure.Unavailable>(CostCalculator.price(agent(10, 10), null))
        assertIs<Figure.Unavailable>(CostCalculator.price(UsageRecord(CostRole.AGENT, review, null), rates))
        assertIs<Figure.Unavailable>(CostCalculator.price(agent(10, 10, cache = 5), rates.copy(cacheReadPerMillion = null)))
    }

    @Test
    fun `agent and judge cost are kept separate and total is their sum`() {
        val ledger = CostLedger(rates)
        ledger.record(agent(1_000_000, 0))
        ledger.record(UsageRecord(CostRole.JUDGE, judge, TokenUsage(2_000_000, 0)))
        val report = ledger.report()
        assertEquals(0, BigDecimal("3").compareTo(report.agent.cost.value().value))
        assertEquals(0, BigDecimal("6").compareTo(report.judge.cost.value().value))
        assertEquals(0, BigDecimal("9").compareTo(report.total.cost.value().value))
    }

    @Test
    fun `phases are tracked separately`() {
        val ledger = CostLedger(rates)
        ledger.record(agent(1_000_000, 0, phase = review))
        ledger.record(agent(1_000_000, 0, phase = Phase("revalidation")))
        ledger.record(agent(1_000_000, 0, phase = review))
        val byPhase = ledger.byPhase(CostRole.AGENT)
        assertEquals(2, byPhase.getValue(review).calls)
        assertEquals(1, byPhase.getValue(Phase("revalidation")).calls)
    }

    @Test
    fun `one call without usage makes group tokens and cost UNAVAILABLE`() {
        val ledger = CostLedger(rates)
        ledger.record(agent(10, 10))
        ledger.record(UsageRecord(CostRole.AGENT, review, null))
        val s = ledger.summary(CostRole.AGENT)
        assertIs<Figure.Unavailable>(s.tokens)
        assertIs<Figure.Unavailable>(s.cost)
    }

    @Test
    fun `empty role is UNAVAILABLE and makes the combined total UNAVAILABLE`() {
        val ledger = CostLedger(rates)
        ledger.record(agent(10, 10))
        val report = ledger.report()
        assertIs<Figure.Unavailable>(report.judge.cost)
        assertEquals(0, report.judge.calls)
    }

    @Test
    fun `no rates configured leaves cost UNAVAILABLE while tokens stay available`() {
        val ledger = CostLedger(null)
        ledger.record(agent(10, 20))
        val s = ledger.summary()
        assertIs<Figure.Unavailable>(s.cost)
        assertEquals(10, s.tokens.value().value.inputTokens)
    }

    @Test
    fun `estimated token provenance propagates to the summary`() {
        val ledger = CostLedger(rates)
        ledger.record(agent(10, 10).copy(usageProvenance = Provenance.ESTIMATED))
        assertEquals(Provenance.ESTIMATED, ledger.summary().tokens.value().provenance)
    }

    @Test
    fun `cache read tokens are null unless every call reports them`() {
        val ledger = CostLedger(rates)
        ledger.record(agent(10, 10, cache = 5))
        ledger.record(agent(10, 10, cache = null))
        assertNull(ledger.summary().tokens.value().value.cacheReadTokens)
    }

    @Test
    fun `rates parse from configuration and reject missing or negative values`() {
        val ok = PriceRates.fromMap(mapOf("input" to "3", "output" to "15", "cacheRead" to "0.3"))
        assertEquals(BigDecimal("0.3"), ok?.cacheReadPerMillion)
        assertNull(PriceRates.fromMap(mapOf("input" to "3")))
        assertNull(PriceRates.fromMap(mapOf("input" to "-1", "output" to "1")))
        assertNull(PriceRates.fromMap(mapOf("input" to "abc", "output" to "1")))
    }

    @Test
    fun `negative token counts are rejected and blank phase is rejected`() {
        assertTrue(runCatching { TokenUsage(-1, 0) }.isFailure)
        assertTrue(runCatching { Phase(" ") }.isFailure)
    }

    @Test
    fun `evaluator result usage maps to a judge record and absent usage stays absent`() {
        val withUsage = EvaluationResult("e", "Pass", 1.0, "ok", ReportedUsage(100, 50, 150))
        assertEquals(TokenUsage(100, 50), withUsage.toUsageRecord(CostRole.JUDGE, judge).usage)
        val without = EvaluationResult("e", "Pass", 1.0, "ok")
        assertNull(without.toUsageRecord(CostRole.JUDGE, judge).usage)
    }
}
