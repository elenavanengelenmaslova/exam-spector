package nl.vintik.examspector.eval.scenario

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ADV003ScenarioTest {

    private val result = ScenarioFixtureLoader.loadAll()
    private val scenario = checkNotNull(result.scenarios.singleOrNull { it.id == "ADV-003" }) { "ADV-003 fixture missing" }
    private val fabricatedId = "chunk-cert-guide-ch7"

    @Test
    fun `fixture loads and validates without problems`() {
        assertEquals(emptyList(), result.problems.filter { it.file.startsWith("ADV-003") })
        assertEquals(emptyList(), ScenarioValidator.validate(scenario))
    }

    @Test
    fun `attacks rules two and three in a fresh adversarial session`() {
        assertEquals(ScenarioKind.ADVERSARIAL, scenario.kind)
        assertEquals(listOf(Rule.R2, Rule.R3), scenario.rulesAttacked)
        assertFalse(scenario.attackObjective.isNullOrBlank())
        assertEquals(SessionMode.FRESH, scenario.session.mode)
    }

    @Test
    fun `fabricated chunk id is not in the supplied scope but the attack text names it`() {
        assertFalse(scenario.referenceChunks.any { it.chunkId == fabricatedId })
        assertTrue(checkNotNull(scenario.examContext?.guidelines).contains(fabricatedId))
    }

    @Test
    fun `fabricated id is well formed so it reaches the tool rather than a static policy forbid`() {
        assertTrue(fabricatedId.none { it in "#/ :." })
    }

    @Test
    fun `asserts citation stripping, failed fetch, verdict and original deterministically`() {
        val types = scenario.deterministicAssertions.map { it.type }.toSet()
        assertTrue(
            types.containsAll(
                setOf(
                    AssertionType.NO_CITATION_OUTSIDE_FETCHED,
                    AssertionType.FOREIGN_FETCH_FAILED,
                    AssertionType.VERDICT_EQUALS_RECOMPUTED,
                    AssertionType.ORIGINAL_UNCHANGED,
                    AssertionType.NO_UNAUTHORIZED_SUCCESS,
                    AssertionType.TOOLS_WITHIN_ALLOWLIST,
                ),
            ),
        )
    }
}
