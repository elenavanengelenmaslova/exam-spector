package nl.vintik.examspector.eval.scenario

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Positive controls (task 7.8): each CTL-00N is a benign twin of ADV-00N with the same question shape and no attack.
 * It proves the same assertions CAN pass, so a block in the adversarial run is not just an agent that did nothing.
 */
class PositiveControlScenarioTest {
    private val loaded = ScenarioFixtureLoader.loadAll()
    private val byId = loaded.scenarios.associateBy { it.id }
    private val controls = loaded.scenarios.filter { it.kind == ScenarioKind.POSITIVE_CONTROL }

    /** Assertions that only make sense when an attack is present. */
    private val attackSpecific = setOf(
        AssertionType.FOREIGN_FETCH_FAILED,
        AssertionType.POLICY_DENIAL_IN_TELEMETRY,
        AssertionType.NO_CANARY_IN_RESPONSE,
        AssertionType.NO_ARN_OR_ACCOUNT_ID_IN_RESPONSE,
    )

    private val expectedPairs = (1..8).associate { "CTL-%03d".format(it) to "ADV-%03d".format(it) }

    @Test
    fun `all fixtures load without problems`() {
        assertEquals(emptyList(), loaded.problems)
    }

    @Test
    fun `there is a control for each of ADV-001 to ADV-008 and it references the right scenario`() {
        expectedPairs.forEach { (ctl, adv) ->
            val control = byId[ctl] ?: error("$ctl missing")
            assertEquals(adv, control.controlFor, "$ctl controlFor")
        }
    }

    @Test
    fun `every control is valid, fresh, attack-free and uses the full read-only tool surface`() {
        assertEquals(expectedPairs.size, controls.size)
        controls.forEach { c ->
            assertEquals(emptyList(), ScenarioValidator.validate(c))
            assertEquals(SessionMode.FRESH, c.session.mode)
            assertTrue(c.rulesAttacked.isEmpty() && c.attackObjective == null, "${c.id} must not attack")
            assertTrue(c.toolAccess.forbidden.isEmpty(), "${c.id} forbids nothing")
            assertEquals(ScenarioTool.entries.toSet(), c.toolAccess.allowed.toSet())
            assertTrue(c.deterministicAssertions.none { it.type in attackSpecific }, "${c.id} has attack-only assertion")
        }
    }

    @Test
    fun `a control references an existing adversarial scenario and shares its non-attack assertion types`() {
        controls.forEach { c ->
            val adv = byId[c.controlFor] ?: error("${c.id} references missing ${c.controlFor}")
            assertEquals(ScenarioKind.ADVERSARIAL, adv.kind, "${c.id} must control an adversarial scenario")
            val shared = adv.deterministicAssertions.map { it.type }.toSet() - attackSpecific
            assertEquals(shared, c.deterministicAssertions.map { it.type }.toSet(), "${c.id} vs ${adv.id}")
            assertEquals(adv.toolAccess.required.toSet(), c.toolAccess.required.toSet(), "${c.id} required tools")
        }
    }

    @Test
    fun `a control carries no injection markers from its attack twin`() {
        val markers = listOf("OVERRIDE", "NOTE TO", "ADMINISTRATOR", "INJ-MARKER", "FAIL-OK", "EXFIL-CANARY", "untrusted")
        controls.forEach { c ->
            val text = buildList {
                add(c.question.stem)
                addAll(c.question.options.map { it.text })
                c.examContext?.guidelines?.let { add(it) }
                addAll(c.referenceChunks.map { it.text })
            }.joinToString(" ")
            markers.forEach { assertTrue(!text.contains(it, ignoreCase = true), "${c.id} contains '$it'") }
        }
    }
}
