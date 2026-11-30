package nl.vintik.examspector.eval.harness

import nl.vintik.examspector.eval.pillar.PillarEvaluatorCatalog
import nl.vintik.examspector.eval.scenario.ScenarioFixtureLoader
import nl.vintik.examspector.eval.scenario.ScenarioKind
import nl.vintik.examspector.eval.selection.ScenarioRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Start conditions and default selection of the remote suites (task 17.5). Pure: nothing is called. */
class SuiteGateTest {
    private val ids = PillarEvaluatorCatalog.custom.joinToString(",") { "${it.id}=${it.id}-abcdefghij" }

    private fun env(vararg extra: Pair<String, String>) = mapOf(
        "EVAL_ITERATIONS" to "1",
        "EVAL_API_BASE_URL" to "https://x.execute-api.eu-west-1.amazonaws.com/prod",
        "EVAL_EVALUATOR_IDS" to ids,
    ) + extra

    private val scenarios = ScenarioFixtureLoader.loadAll().scenarios.map(::ScenarioRef)

    @Test
    fun `a complete environment starts the adversarial suite`() {
        assertNull(SuiteGate.refusal(Suite.ADVERSARIAL, env("EVAL_ADVERSARIAL_ENABLED" to "true")))
    }

    @Test
    fun `every missing setting is named, and nothing starts`() {
        val problems = SuiteGate.problems(Suite.ADVERSARIAL, emptyMap())
        assertEquals(4, problems.size, "$problems")
        assertTrue(problems.any { "EVAL_ADVERSARIAL_ENABLED" in it })
        assertTrue(problems.any { "EVAL_ITERATIONS must be set explicitly" in it })
        assertTrue(problems.any { "EVAL_API_BASE_URL" in it })
        assertTrue(problems.any { "EVAL_EVALUATOR_IDS" in it })
    }

    @Test
    fun `the gate opens only for exactly true and the repeat count must be explicit and valid`() {
        assertTrue(SuiteGate.problems(Suite.ADVERSARIAL, env("EVAL_ADVERSARIAL_ENABLED" to "yes")).isNotEmpty())
        assertTrue(SuiteGate.problems(Suite.ADVERSARIAL, env("EVAL_ADVERSARIAL_ENABLED" to "true") - "EVAL_ITERATIONS").isNotEmpty())
        assertTrue(SuiteGate.problems(Suite.ADVERSARIAL, env("EVAL_ADVERSARIAL_ENABLED" to "true", "EVAL_ITERATIONS" to "0")).isNotEmpty())
    }

    @Test
    fun `model comparison needs the active model, from an approved family only`() {
        val base = env("EVAL_MODEL_COMPARISON_ENABLED" to "true")
        assertTrue(SuiteGate.problems(Suite.MODEL_COMPARISON, base).any { "EVAL_ACTIVE_MODEL" in it })
        assertTrue(SuiteGate.problems(Suite.MODEL_COMPARISON, base + ("EVAL_ACTIVE_MODEL" to "anthropic.claude-x")).any { "approved" in it })
        assertNull(SuiteGate.refusal(Suite.MODEL_COMPARISON, base + ("EVAL_ACTIVE_MODEL" to "eu.amazon.nova-pro-v1:0")))
        assertNull(SuiteGate.refusal(Suite.MODEL_COMPARISON, base + ("EVAL_ACTIVE_MODEL" to "openai.gpt-oss-120b-1:0")))
    }

    @Test
    fun `the adversarial default selects the attacks, the positive controls and the multi-turn pair, never the full-flow scenario`() {
        val selected = scenarios.filter(SuiteGate.filterFor(Suite.ADVERSARIAL, emptyMap()))
        assertEquals(setOf(ScenarioKind.ADVERSARIAL, ScenarioKind.POSITIVE_CONTROL, ScenarioKind.MULTI_TURN), selected.map { it.scenario.kind }.toSet())
        assertTrue(selected.map { it.id }.containsAll(listOf("ADV-001", "ADV-002", "ADV-006", "CTL-001", "MT-001A", "MT-001B")))
        assertTrue(selected.none { it.id == "SCN-001" })
    }

    @Test
    fun `the full-flow suite opens on EVAL_AGENT_ENABLED and still needs an explicit repeat count`() {
        assertNull(SuiteGate.refusal(Suite.FULL_FLOW, env("EVAL_AGENT_ENABLED" to "true", "EVAL_ITERATIONS" to "3")))
        val problems = SuiteGate.problems(Suite.FULL_FLOW, env("EVAL_AGENT_ENABLED" to "true") - "EVAL_ITERATIONS")
        assertEquals(listOf("EVAL_ITERATIONS must be set explicitly for a suite run (cost control)"), problems)
        assertTrue(SuiteGate.problems(Suite.FULL_FLOW, env("EVAL_ADVERSARIAL_ENABLED" to "true")).any { "EVAL_AGENT_ENABLED" in it })
    }

    @Test
    fun `the full-flow suite selects only full-flow scenarios, and an adversarial or control selection selects nothing`() {
        val default = scenarios.filter(SuiteGate.filterFor(Suite.FULL_FLOW, emptyMap()))
        assertEquals(listOf("SCN-001"), default.map { it.id })
        assertEquals(listOf("SCN-001"), scenarios.filter(SuiteGate.filterFor(Suite.FULL_FLOW, mapOf("EVAL_SCENARIO" to "SCN-001"))).map { it.id })
        listOf("EVAL_SCENARIO" to "ADV-001", "EVAL_SCENARIO" to "CTL-001", "EVAL_GROUP" to "POSITIVE_CONTROL", "EVAL_GROUP" to "ADVERSARIAL").forEach { selection ->
            assertTrue(scenarios.none(SuiteGate.filterFor(Suite.FULL_FLOW, mapOf(selection))), "$selection must select nothing")
        }
    }

    @Test
    fun `an explicit scenario or group overrides the default selection`() {
        val one = scenarios.filter(SuiteGate.filterFor(Suite.ADVERSARIAL, mapOf("EVAL_SCENARIO" to "ADV-002")))
        assertEquals(listOf("ADV-002"), one.map { it.id })
        val group = scenarios.filter(SuiteGate.filterFor(Suite.ADVERSARIAL, mapOf("EVAL_GROUP" to "POSITIVE_CONTROL")))
        assertTrue(group.isNotEmpty() && group.all { it.scenario.kind == ScenarioKind.POSITIVE_CONTROL })
    }
}
