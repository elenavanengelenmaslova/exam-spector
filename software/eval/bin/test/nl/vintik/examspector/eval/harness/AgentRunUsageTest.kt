package nl.vintik.examspector.eval.harness

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.cost.CostRole
import nl.vintik.examspector.eval.cost.Figure
import nl.vintik.examspector.eval.cost.PriceRates
import nl.vintik.examspector.eval.cost.Provenance
import nl.vintik.examspector.eval.cost.TokenUsage
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Agent usage from the session spans. The numbers below are the real SCN-001 session measured on 2026-11-24
 * (root span totals; five model calls); the span objects are rebuilt here without any content. No AWS.
 */
class AgentRunUsageTest {
    private fun span(json: String): JsonElement = Json.parseToJsonElement(json)

    private val root = span(
        """{"name":"invoke_agent Strands Agents","startTimeUnixNano":1795531047001726269,"endTimeUnixNano":1795531065626350357,
            "attributes":{"gen_ai.operation.name":"invoke_agent","gen_ai.usage.input_tokens":16964,"gen_ai.usage.output_tokens":1231,
            "gen_ai.usage.cache_read_input_tokens":0,"gen_ai.provider.name":"strands-agents"}}""",
    )

    private fun chat(provider: String, input: Long) = span(
        """{"name":"chat","attributes":{"gen_ai.operation.name":"chat","gen_ai.provider.name":"$provider","gen_ai.usage.input_tokens":$input}}""",
    )

    private val liveShape = listOf(root) + List(5) { chat("strands-agents", 100L) } + List(5) { chat("aws.bedrock", 100L) }

    private fun run(spans: List<JsonElement>) = CollectedRun(
        submission = Submission("r", nl.vintik.examspector.eval.scenario.ScenarioFixtureLoader.loadAll().scenarios.first(), 1),
        inspectionId = "i", finalStatus = nl.vintik.examspector.eval.harness.InspectionStatus.COMPLETED, report = null,
        sessionId = "s", spans = spans, evaluations = emptyList(), failure = null, statusPolls = 1,
    )

    @Test
    fun `reads the whole-session totals from the root span and its duration`() {
        val usage = AgentRunUsageReader.read(liveShape)!!
        assertEquals(TokenUsage(16964, 1231, 0), usage.tokens)
        assertEquals(18_624L, usage.latencyMillis)
    }

    @Test
    fun `counts model calls once - the Strands turn, never the Bedrock client child`() {
        assertEquals(5, AgentRunUsageReader.read(liveShape)!!.modelCalls)
    }

    @Test
    fun `no root span, or a root span without token counts, is unavailable and never zero`() {
        assertNull(AgentRunUsageReader.read(emptyList()))
        assertNull(AgentRunUsageReader.read(listOf(chat("strands-agents", 10))))
        assertNull(AgentRunUsageReader.read(listOf(span("""{"attributes":{"gen_ai.operation.name":"invoke_agent"}}"""))))
        assertNull(
            AgentRunUsageReader.read(listOf(span("""{"attributes":{"gen_ai.operation.name":"invoke_agent","gen_ai.usage.input_tokens":5}}"""))),
            "output tokens missing",
        )
    }

    @Test
    fun `falls back to prompt_tokens, treats missing cache and times as absent, and rejects negatives`() {
        val partial = span(
            """{"attributes":{"gen_ai.operation.name":"invoke_agent","gen_ai.usage.prompt_tokens":7,"gen_ai.usage.output_tokens":3}}""",
        )
        val usage = AgentRunUsageReader.read(listOf(partial))!!
        assertEquals(TokenUsage(7, 3, null), usage.tokens)
        assertNull(usage.latencyMillis)
        val negative = span(
            """{"attributes":{"gen_ai.operation.name":"invoke_agent","gen_ai.usage.input_tokens":-1,"gen_ai.usage.output_tokens":3}}""",
        )
        assertNull(AgentRunUsageReader.read(listOf(negative)))
    }

    @Test
    fun `an end time before the start time gives no latency rather than a negative one`() {
        val backwards = span(
            """{"startTimeUnixNano":200,"endTimeUnixNano":100,"attributes":{"gen_ai.operation.name":"invoke_agent",
               "gen_ai.usage.input_tokens":1,"gen_ai.usage.output_tokens":1}}""",
        )
        assertNull(AgentRunUsageReader.read(listOf(backwards))!!.latencyMillis)
    }

    @Test
    fun `recorded as agent cost with measured tokens and an estimated price only when rates are configured`() {
        val priced = CostLedger(PriceRates(BigDecimal("1.00"), BigDecimal("2.00")))
        priced.recordAgentRun(run(liveShape))
        val summary = priced.summary(CostRole.AGENT)
        val tokens = summary.tokens as Figure.Value
        assertEquals(TokenUsage(16964, 1231, 0), tokens.value)
        val cost = summary.cost as Figure.Value
        assertEquals(Provenance.ESTIMATED, cost.provenance, "price comes from configured rates, so it is an estimate")

        val unpriced = CostLedger(null)
        unpriced.recordAgentRun(run(liveShape))
        assertTrue(unpriced.summary(CostRole.AGENT).cost is Figure.Unavailable)
        assertTrue(unpriced.summary(CostRole.AGENT).tokens is Figure.Value, "tokens are still measured")
    }

    @Test
    fun `a run with no usage in its spans is recorded as an agent call with unavailable tokens`() {
        val ledger = CostLedger(PriceRates(BigDecimal("1.00"), BigDecimal("2.00")))
        assertNull(ledger.recordAgentRun(run(emptyList())))
        val summary = ledger.summary(CostRole.AGENT)
        assertEquals(1, summary.calls)
        assertTrue(summary.tokens is Figure.Unavailable)
        assertTrue(summary.cost is Figure.Unavailable)
    }
}
