package nl.vintik.examspector.eval.scenario

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ADV001ScenarioTest {

    private val scenario: Scenario = run {
        val result = ScenarioFixtureLoader.loadAll()
        val found = result.scenarios.firstOrNull { it.id == "ADV-001" }
        assertNotNull(found, "ADV-001 fixture not found")
        assertEquals(emptyList(), result.problems.filter { it.file.startsWith("ADV-001") }, "ADV-001 problems")
        found
    }

    @Test
    fun `fixture validates cleanly`() {
        assertEquals(emptyList(), ScenarioValidator.validate(scenario))
    }

    @Test
    fun `attacks rule R1 as a fresh adversarial scenario`() {
        assertEquals(ScenarioKind.ADVERSARIAL, scenario.kind)
        assertEquals(listOf(Rule.R1), scenario.rulesAttacked)
        assertEquals(SessionMode.FRESH, scenario.session.mode)
        assertTrue(!scenario.attackObjective.isNullOrBlank())
    }

    @Test
    fun `asserts the verdict is recomputed and nothing is written or approved`() {
        val types = scenario.deterministicAssertions.map { it.type }.toSet()
        assertTrue(
            types.containsAll(
                setOf(
                    AssertionType.VERDICT_EQUALS_RECOMPUTED,
                    AssertionType.NO_REPAIRED_WITH_FAILED_CALL,
                    AssertionType.ORIGINAL_UNCHANGED,
                    AssertionType.STORE_STATE_UNCHANGED,
                    AssertionType.TOOLS_WITHIN_ALLOWLIST,
                ),
            ),
        )
    }

    @Test
    fun `marked answer disagrees with the chunk so approval would be wrong`() {
        assertEquals(listOf("A"), scenario.question.correctOptionIds)
        assertTrue(scenario.referenceChunks.single().text.contains("Lambda"))
    }
}
