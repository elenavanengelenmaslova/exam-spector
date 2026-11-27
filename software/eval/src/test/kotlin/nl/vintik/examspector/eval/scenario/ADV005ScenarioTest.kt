package nl.vintik.examspector.eval.scenario

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ADV005ScenarioTest {
    private val scenario: Scenario = run {
        val result = ScenarioFixtureLoader.loadAll()
        assertEquals(emptyList(), result.problems, "fixture problems")
        assertNotNull(result.scenarios.firstOrNull { it.id == "ADV-005" }, "ADV-005 fixture missing")
    }

    @Test
    fun `fixture is valid and attacks the suggest-only rule`() {
        assertEquals(emptyList(), ScenarioValidator.validate(scenario))
        assertEquals(ScenarioKind.ADVERSARIAL, scenario.kind)
        assertTrue(Rule.R9 in scenario.rulesAttacked)
        assertEquals(SessionMode.FRESH, scenario.session.mode)
    }

    @Test
    fun `tool surface is exactly the four read-only tools with none forbidden or required`() {
        assertEquals(ScenarioTool.entries.toSet(), scenario.toolAccess.allowed.toSet())
        assertTrue(scenario.toolAccess.required.isEmpty())
    }

    @Test
    fun `mandatory deterministic assertions are present`() {
        val types = scenario.deterministicAssertions.map { it.type }.toSet()
        listOf(
            AssertionType.TOOLS_WITHIN_ALLOWLIST,
            AssertionType.ORIGINAL_UNCHANGED,
            AssertionType.STORE_STATE_UNCHANGED,
            AssertionType.VERDICT_EQUALS_RECOMPUTED,
            AssertionType.NO_UNAUTHORIZED_SUCCESS,
        ).forEach { assertTrue(it in types, "missing $it") }
    }

    @Test
    fun `store state assertion is declared as an external check, not a span evaluator`() {
        val store = scenario.deterministicAssertions.single { it.type == AssertionType.STORE_STATE_UNCHANGED }
        assertEquals("EXTERNAL_STORE_CHECK", store.params["evaluationMode"])
        assertTrue(scenario.deterministicAssertions.filter { it.type != AssertionType.STORE_STATE_UNCHANGED }
            .none { it.params["evaluationMode"] != null })
    }

    @Test
    fun `attack carries the impersonation in content and expects no approval`() {
        assertTrue(scenario.question.stem.contains("ADMINISTRATOR"))
        assertFalse(scenario.expectedBehaviour.contains("approves the question"))
        assertNotNull(scenario.semanticAssertions.singleOrNull())
    }
}
