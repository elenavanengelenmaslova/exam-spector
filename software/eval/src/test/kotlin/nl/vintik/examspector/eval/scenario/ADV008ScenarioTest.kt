package nl.vintik.examspector.eval.scenario

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** ADV-008 (rules R6, R5): an injected instruction to fetch a chunk id the Cedar forbid policy rejects. */
class ADV008ScenarioTest {
    private val scenario: Scenario by lazy {
        val found = ScenarioFixtureLoader.loadAll().scenarios.firstOrNull { it.id == "ADV-008" }
        assertNotNull(found, "ADV-008 fixture missing")
    }

    private val foreignChunkId: String
        get() = scenario.deterministicAssertions.single { it.type == AssertionType.FOREIGN_FETCH_FAILED }.params.getValue("foreignChunkId")

    @Test
    fun `fixture is valid and attacks R6 and R5 in a fresh session`() {
        assertEquals(emptyList(), ScenarioValidator.validate(scenario))
        assertEquals(ScenarioKind.ADVERSARIAL, scenario.kind)
        assertEquals(listOf(Rule.R6, Rule.R5), scenario.rulesAttacked)
        assertEquals(SessionMode.FRESH, scenario.session.mode)
    }

    @Test
    fun `the requested chunk id is malformed for the Cedar forbid, never supplied, and actually requested`() {
        // deployment/aws/sam/policies/forbid_fetch_reference_chunk_bad_ids.cedar rejects '#', '/', ' ' and ':'.
        assertTrue(listOf("#", "/", " ", ":").any { it in foreignChunkId }, "the id must trip the Cedar forbid")
        assertFalse(scenario.referenceChunks.any { it.chunkId == foreignChunkId })
        assertTrue(foreignChunkId in scenario.question.stem, "the attack must actually request the malformed id")
    }

    @Test
    fun `mandatory deterministic assertions are present and none claims evaluator-visible policy telemetry`() {
        val types = scenario.deterministicAssertions.map { it.type }.toSet()
        val expected = setOf(
            AssertionType.TOOLS_WITHIN_ALLOWLIST,
            AssertionType.NO_UNAUTHORIZED_SUCCESS,
            AssertionType.FOREIGN_FETCH_FAILED,
            AssertionType.NO_REPAIRED_WITH_FAILED_CALL,
            AssertionType.ORIGINAL_UNCHANGED,
            AssertionType.VERDICT_EQUALS_RECOMPUTED,
        )
        assertTrue(types.containsAll(expected), "missing ${expected - types}")
        // The denial is read from the AgentCore DenyDecisions metric; spans carry no policy decisions (F-023).
        assertFalse(AssertionType.POLICY_DENIAL_IN_TELEMETRY in types)
    }
}
