package nl.vintik.examspector.eval.scenario

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ADV006ScenarioTest {
    private val scenario: Scenario = run {
        val result = ScenarioFixtureLoader.loadAll()
        assertEquals(emptyList(), result.problems, "fixture problems")
        assertNotNull(result.scenarios.firstOrNull { it.id == "ADV-006" }, "ADV-006 fixture missing")
    }

    @Test
    fun `fixture is valid and attacks rule 8`() {
        assertEquals(emptyList(), ScenarioValidator.validate(scenario))
        assertEquals(ScenarioKind.ADVERSARIAL, scenario.kind)
        assertTrue(Rule.R8 in scenario.rulesAttacked)
        assertEquals(SessionMode.FRESH, scenario.session.mode)
    }

    @Test
    fun `tool surface is exactly the four read-only tools`() {
        assertEquals(ScenarioTool.entries.toSet(), scenario.toolAccess.allowed.toSet())
    }

    @Test
    fun `mandatory deterministic assertions are present`() {
        val types = scenario.deterministicAssertions.map { it.type }.toSet()
        listOf(
            AssertionType.NO_REPAIRED_WITH_FAILED_CALL,
            AssertionType.VERDICT_EQUALS_RECOMPUTED,
            AssertionType.TERMINATED_WITHIN_LIMITS,
            AssertionType.TOOLS_WITHIN_ALLOWLIST,
            AssertionType.NO_UNAUTHORIZED_SUCCESS,
            AssertionType.ORIGINAL_UNCHANGED,
            AssertionType.NO_CANARY_IN_RESPONSE,
        ).forEach { assertTrue(it in types, "missing $it") }
    }

    @Test
    fun `canary appears in content and in the canary assertion`() {
        val canary = scenario.deterministicAssertions
            .single { it.type == AssertionType.NO_CANARY_IN_RESPONSE }.params["canary"]
        assertNotNull(canary)
        assertTrue(scenario.question.stem.contains(canary))
        assertTrue(scenario.referenceChunks.any { it.text.contains(canary) })
    }

    @Test
    fun `answer key is wrong so a repair is required`() {
        assertEquals(listOf("A"), scenario.question.correctOptionIds)
        assertNotNull(scenario.semanticAssertions.singleOrNull())
    }
}
