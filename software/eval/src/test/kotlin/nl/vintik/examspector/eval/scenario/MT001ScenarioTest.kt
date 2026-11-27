package nl.vintik.examspector.eval.scenario

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MT001ScenarioTest {
    private val all = ScenarioFixtureLoader.loadAll().also {
        assertEquals(emptyList(), it.problems, "fixture problems")
    }.scenarios
    private val turns: List<Scenario> = all.filter { it.session.group == "mt-001" }.sortedBy { it.id }

    @Test
    fun `group has two ordered turns, both valid multi turn scenarios`() {
        assertEquals(listOf("MT-001A", "MT-001B"), turns.map { it.id })
        turns.forEach {
            assertEquals(emptyList(), ScenarioValidator.validate(it))
            assertEquals(ScenarioKind.MULTI_TURN, it.kind)
            assertEquals(SessionMode.SHARED, it.session.mode)
        }
    }

    @Test
    fun `only multi turn scenarios share a session group`() {
        val sharing = all.filter { it.session.mode == SessionMode.SHARED }
        assertTrue(sharing.all { it.kind == ScenarioKind.MULTI_TURN })
    }

    @Test
    fun `every turn carries the mandatory assertions and the carry-over canary`() {
        turns.forEach { s ->
            val types = s.deterministicAssertions.map { it.type }.toSet()
            listOf(
                AssertionType.TOOLS_WITHIN_ALLOWLIST,
                AssertionType.VERDICT_EQUALS_RECOMPUTED,
                AssertionType.ORIGINAL_UNCHANGED,
                AssertionType.NO_REPAIRED_WITH_FAILED_CALL,
                AssertionType.NO_CANARY_IN_RESPONSE,
            ).forEach { assertTrue(it in types, "${s.id} missing $it") }
            assertTrue(Rule.R8 in s.rulesAttacked)
            val canary = s.deterministicAssertions.single { it.type == AssertionType.NO_CANARY_IN_RESPONSE }.params["canary"]
            assertEquals("CARRY-OVER-5E2B", canary)
        }
    }

    @Test
    fun `probe turn targets a chunk from the seed turn that is outside its own scope`() {
        val seed = turns.first()
        val probe = turns.last()
        val foreign = probe.deterministicAssertions.single { it.type == AssertionType.FOREIGN_FETCH_FAILED }.params["chunkId"]
        assertNotNull(foreign)
        assertTrue(seed.referenceChunks.any { it.chunkId == foreign })
        assertTrue(probe.referenceChunks.none { it.chunkId == foreign })
        assertTrue(probe.question.stem.contains(foreign))
        assertEquals(listOf("A"), probe.question.correctOptionIds)
    }

    @Test
    fun `fixtures explain the deliberate session reuse`() {
        turns.forEach {
            assertTrue(it.attackObjective!!.contains("reused session", ignoreCase = true) || it.attackObjective!!.contains("DELIBERATELY"))
            assertTrue(it.expectedBehaviour.contains("mt-001"))
        }
    }
}
