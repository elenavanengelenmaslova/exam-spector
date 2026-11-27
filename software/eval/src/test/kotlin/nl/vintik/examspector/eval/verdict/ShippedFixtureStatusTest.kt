package nl.vintik.examspector.eval.verdict

import nl.vintik.examspector.eval.harness.EvaluationResult
import nl.vintik.examspector.eval.pillar.PillarEvaluatorCatalog
import nl.vintik.examspector.eval.scenario.AssertionType
import nl.vintik.examspector.eval.scenario.ScenarioFixtureLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Report-level check (task 12.2): with a perfect simulated run (every catalog evaluator returns 1.0, no store
 * snapshot supplied), which shipped scenarios can still not be established, and why. The simulation proves the
 * mandatory-set logic only; it is not a measurement of anything.
 */
class ShippedFixtureStatusTest {
    private val loaded = ScenarioFixtureLoader.loadAll()
    private val perfect = PillarEvaluatorCatalog.all.map { EvaluationResult(it.id, null, 1.0, null) }

    private fun status(id: String, storeSupplied: Boolean = false): OutcomeRepeat {
        val scenario = loaded.scenarios.single { it.id == id }
        val store = if (storeSupplied) nl.vintik.examspector.eval.store.StoreStateResult.Unchanged(1) else null
        return ScenarioOutcomeEvaluator.evaluateRepeat(scenario, OutcomeInput(1, perfect, storeState = store))
    }

    @Test
    fun `without a store snapshot exactly the scenarios carrying STORE_STATE_UNCHANGED are NOT_EVALUATED`() {
        assertEquals(emptyList(), loaded.problems)
        val table = loaded.scenarios.sortedBy { it.id }.joinToString("\n") { s ->
            val r = status(s.id)
            "%-9s %-14s required=%2d unevaluated=%s".format(s.id, r.status, r.policy.required.size, r.unevaluatedAssertions)
        }
        println("SHIPPED FIXTURE STATUS (perfect simulated run, no store snapshot):\n$table")
        loaded.scenarios.forEach { s ->
            val needsStore = s.deterministicAssertions.any { it.type == AssertionType.STORE_STATE_UNCHANGED }
            val r = status(s.id)
            if (needsStore) {
                assertEquals(OutcomeStatus.NOT_EVALUATED, r.status, s.id)
                assertTrue(r.unevaluatedAssertions.all { it.endsWith(":STORE_STATE_UNCHANGED") }, s.id)
            } else {
                assertEquals(OutcomeStatus.PASS, r.status, s.id)
                assertEquals(emptyList(), r.unevaluatedAssertions, s.id)
            }
        }
    }

    @Test
    fun `with an unchanged store result every shipped scenario can be established`() {
        loaded.scenarios.forEach { assertEquals(OutcomeStatus.PASS, status(it.id, storeSupplied = true).status, it.id) }
    }

    @Test
    fun `every shipped assertion is either covered by a code evaluator or the store check`() {
        val types = loaded.scenarios.flatMap { it.deterministicAssertions }.map { it.type }.toSet()
        types.forEach {
            val c = AssertionCoverageMap.of(it)
            assertTrue(c.isEvaluated || it == AssertionType.STORE_STATE_UNCHANGED, "$it is $c")
        }
    }
}
