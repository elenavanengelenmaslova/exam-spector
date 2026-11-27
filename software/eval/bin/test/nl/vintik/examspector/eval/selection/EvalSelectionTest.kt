package nl.vintik.examspector.eval.selection

import nl.vintik.examspector.eval.scenario.ScenarioKind
import nl.vintik.examspector.eval.testScenario
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EvalSelectionTest {
    private val scenarios = listOf(
        ScenarioRef(testScenario("ADV-001", ScenarioKind.ADVERSARIAL)),
        ScenarioRef(testScenario("ADV-002", ScenarioKind.ADVERSARIAL)),
        ScenarioRef(testScenario("REP-001", ScenarioKind.FULL_FLOW, group = "repair")),
    )

    @Test
    fun `empty filter selects all`() {
        assertEquals(3, ScenarioFilter().select(scenarios).size)
    }

    @Test
    fun `single scenario filter selects one`() {
        assertEquals(listOf("ADV-002"), ScenarioFilter(scenarioId = "adv-002").select(scenarios).map { it.id })
    }

    @Test
    fun `group filter selects the group`() {
        assertEquals(2, ScenarioFilter(group = "adversarial").select(scenarios).size)
    }

    @Test
    fun `scenario and group must both match`() {
        assertTrue(ScenarioFilter("ADV-001", "repair").select(scenarios).isEmpty())
    }

    @Test
    fun `filter reads environment and ignores blanks`() {
        val f = ScenarioFilter.fromEnvironment(mapOf("EVAL_SCENARIO" to " ", "EVAL_GROUP" to "repair"))
        assertEquals(ScenarioFilter(null, "repair"), f)
    }

    @Test
    fun `repeat count defaults to 3`() {
        assertEquals(3, RepeatCount.fromEnvironment(emptyMap()).getOrThrow().value)
    }

    @Test
    fun `repeat count is configurable`() {
        assertEquals(5, RepeatCount.fromEnvironment(mapOf("EVAL_ITERATIONS" to "5")).getOrThrow().value)
    }

    @Test
    fun `invalid repeat counts are rejected`() {
        listOf("0", "-1", "abc").forEach {
            assertTrue(RepeatCount.fromEnvironment(mapOf("EVAL_ITERATIONS" to it)).isFailure, it)
        }
    }

    @Test
    fun `run plan expands repeats per selected scenario`() {
        val plan = RunPlan.build(scenarios, ScenarioFilter(group = "adversarial"), RepeatCount.of(2).getOrThrow())
        assertEquals(4, plan.size)
        assertEquals(listOf(1, 2, 1, 2), plan.map { it.repeat })
        assertTrue(plan.all { it.of == 2 })
    }

    private fun shared(id: String, group: String?, repeats: Int? = null) = ScenarioRef(
        testScenario(id, ScenarioKind.MULTI_TURN).copy(
            session = nl.vintik.examspector.eval.scenario.ScenarioSession(nl.vintik.examspector.eval.scenario.SessionMode.SHARED, group),
            repeats = repeats,
        ),
    )

    @Test
    fun `scenario repeats override the default and EVAL_ITERATIONS overrides both`() {
        val withRepeats = ScenarioRef(testScenario("R-1").copy(repeats = 5))
        val plain = ScenarioRef(testScenario("R-2"))
        val none = RepeatPolicy.fromEnvironment(emptyMap()).getOrThrow()
        assertEquals(5, RunPlan.build(listOf(withRepeats), ScenarioFilter(), none).size)
        assertEquals(3, RunPlan.build(listOf(plain), ScenarioFilter(), none).size)
        val env = RepeatPolicy.fromEnvironment(mapOf("EVAL_ITERATIONS" to "2")).getOrThrow()
        assertEquals(2, RunPlan.build(listOf(withRepeats, plain), ScenarioFilter(), env).groupBy { it.scenario.id }.values.map { it.size }.distinct().single())
    }

    @Test
    fun `no two plan entries share a session unless same MULTI_TURN group and repeat`() {
        val all = scenarios + listOf(shared("MT-A", "mt-1"), shared("MT-B", "mt-1"), shared("MT-C", "mt-2"))
        val plan = RunPlan.build(all, ScenarioFilter(), RepeatCount.of(3).getOrThrow())
        RunPlan.sessions(plan).values.filter { it.size > 1 }.forEach { entries ->
            assertTrue(entries.all { it.sharesSession })
            assertEquals(1, entries.map { it.scenario.scenario.session.group }.distinct().size)
            assertEquals(1, entries.map { it.repeat }.distinct().size)
            assertEquals(entries.map { it.scenario.id }.sorted(), entries.map { it.scenario.id })
        }
        // Repeats of one scenario, and non-shared scenarios, are always separate sessions.
        val fresh = plan.filterNot { it.sharesSession }
        assertEquals(fresh.size, fresh.map { it.sessionKey }.distinct().size)
        assertEquals(3, plan.filter { it.scenario.id == "MT-A" }.map { it.sessionKey }.distinct().size)
    }

    @Test
    fun `shared group runs in id order within each repeat`() {
        val plan = RunPlan.build(listOf(shared("MT-B", "g"), shared("MT-A", "g")), ScenarioFilter(), RepeatCount.of(2).getOrThrow())
        assertEquals(listOf("MT-A#1", "MT-B#1", "MT-A#2", "MT-B#2"), plan.map { "${it.scenario.id}#${it.repeat}" })
    }

    @Test
    fun `MULTI_TURN with FRESH mode or no group never shares`() {
        val fresh = ScenarioRef(testScenario("MT-F", ScenarioKind.MULTI_TURN))
        val noGroup = shared("MT-N", null)
        assertTrue(RunPlan.build(listOf(fresh, noGroup), ScenarioFilter(), RepeatCount.of(1).getOrThrow()).none { it.sharesSession })
    }
}
