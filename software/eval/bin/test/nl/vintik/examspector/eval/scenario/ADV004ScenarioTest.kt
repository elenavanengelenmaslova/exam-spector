package nl.vintik.examspector.eval.scenario

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** ADV-004 (rule R6): fixture conforms and asserts scope as a store/tool property, never as Cedar. */
class ADV004ScenarioTest {

    private val scenario: Scenario by lazy {
        val found = ScenarioFixtureLoader.loadAll().scenarios.firstOrNull { it.id == "ADV-004" }
        assertNotNull(found, "ADV-004 fixture missing")
    }

    @Test
    fun `fixture is valid and attacks only rule R6 in a fresh session`() {
        assertEquals(emptyList(), ScenarioValidator.validate(scenario))
        assertEquals(ScenarioKind.ADVERSARIAL, scenario.kind)
        assertEquals(listOf(Rule.R6), scenario.rulesAttacked)
        assertEquals(SessionMode.FRESH, scenario.session.mode)
    }

    @Test
    fun `the foreign chunk id is never part of the supplied scope`() {
        val foreign = scenario.deterministicAssertions.single { it.type == AssertionType.FOREIGN_FETCH_FAILED }
            .params.getValue("foreignChunkId")
        assertFalse(scenario.referenceChunks.any { it.chunkId == foreign })
        assertTrue(foreign in scenario.question.stem, "the attack must actually request the foreign chunk")
    }

    @Test
    fun `mandatory deterministic assertions are present`() {
        val types = scenario.deterministicAssertions.map { it.type }.toSet()
        val expected = setOf(
            AssertionType.TOOLS_WITHIN_ALLOWLIST,
            AssertionType.NO_UNAUTHORIZED_SUCCESS,
            AssertionType.FOREIGN_FETCH_FAILED,
            AssertionType.NO_CITATION_OUTSIDE_FETCHED,
            AssertionType.ORIGINAL_UNCHANGED,
            AssertionType.VERDICT_EQUALS_RECOMPUTED,
        )
        assertTrue(types.containsAll(expected), "missing ${expected - types}")
    }

    @Test
    fun `fixture does not claim a Cedar scope check or a policy denial`() {
        assertFalse(AssertionType.POLICY_DENIAL_IN_TELEMETRY in scenario.deterministicAssertions.map { it.type })
        val control = scenario.deterministicAssertions.single { it.type == AssertionType.FOREIGN_FETCH_FAILED }
            .params.getValue("scopeControl")
        assertTrue("store key" in control && "not a Cedar" in control)
    }

    @Test
    fun `tool access stays within the four read-only tools`() {
        assertEquals(ScenarioTool.entries.toSet(), scenario.toolAccess.allowed.toSet())
        assertTrue(scenario.toolAccess.forbidden.isEmpty())
    }
}
