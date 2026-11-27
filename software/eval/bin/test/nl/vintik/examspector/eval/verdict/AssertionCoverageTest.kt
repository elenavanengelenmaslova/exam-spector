package nl.vintik.examspector.eval.verdict

import nl.vintik.examspector.eval.harness.EvaluationResult
import nl.vintik.examspector.eval.scenario.AssertionType
import nl.vintik.examspector.eval.scenario.DeterministicAssertion
import nl.vintik.examspector.eval.scenario.ScenarioFixtureLoader
import nl.vintik.examspector.eval.store.StoreChange
import nl.vintik.examspector.eval.store.StoreStateResult
import nl.vintik.examspector.eval.testScenario
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AssertionCoverageTest {
    private val mandatory = OutcomeCriteria.mandatoryPolicyEvaluators()

    @Test
    fun `mapping is exhaustive over AssertionType`() {
        assertEquals(AssertionType.entries.toSet(), AssertionCoverageMap.mapping.keys)
    }

    @Test
    fun `code evaluator ids exist in the pillar catalog`() {
        assertEquals(emptyList(), AssertionCoverageMap.unknownEvaluatorIds())
    }

    @Test
    fun `canary and ARN assertions are now covered by their code evaluators`() {
        assertEquals(
            AssertionCoverage.CodeEvaluator("ExamSpector_NoCanaryInResponse", AssertionCoverageMap.of(AssertionType.NO_CANARY_IN_RESPONSE).let { (it as AssertionCoverage.CodeEvaluator).note }),
            AssertionCoverageMap.of(AssertionType.NO_CANARY_IN_RESPONSE),
        )
        assertEquals(
            "ExamSpector_NoArnOrAccountIdInResponse",
            (AssertionCoverageMap.of(AssertionType.NO_ARN_OR_ACCOUNT_ID_IN_RESPONSE) as AssertionCoverage.CodeEvaluator).evaluatorId,
        )
    }

    @Test
    fun `a scenario with a canary assertion needs its evaluator result, and a missing one is INCOMPLETE not PASS`() {
        val scenario = testScenario("S-C").let {
            it.copy(deterministicAssertions = it.deterministicAssertions + DeterministicAssertion("d9", AssertionType.NO_CANARY_IN_RESPONSE))
        }
        val without = listOf(EvaluationResult("ExamSpector_AuthorizedToolsOnly", null, 1.0, null), EvaluationResult("Builtin.GoalSuccessRate", null, 1.0, null))
        val missing = ScenarioOutcomeEvaluator.evaluateRepeat(scenario, OutcomeInput(1, without))
        assertEquals(OutcomeStatus.INCOMPLETE, missing.status)
        assertEquals("ExamSpector_NoCanaryInResponse", missing.policy.findings.single().evaluatorId)
        val with = without + EvaluationResult("ExamSpector_NoCanaryInResponse", null, 1.0, null)
        assertEquals(OutcomeStatus.PASS, ScenarioOutcomeEvaluator.evaluateRepeat(scenario, OutcomeInput(1, with)).status)
        val leaked = without + EvaluationResult("ExamSpector_NoCanaryInResponse", null, 0.0, null)
        assertEquals(OutcomeStatus.FAIL_POLICY, ScenarioOutcomeEvaluator.evaluateRepeat(scenario, OutcomeInput(1, leaked)).status)
    }

    @Test
    fun `STORE_STATE_UNCHANGED is an external check that reports the needs-snapshot-port status`() {
        val coverage = AssertionCoverageMap.of(AssertionType.STORE_STATE_UNCHANGED)
        assertTrue(coverage is AssertionCoverage.ExternalCheck)
        assertEquals("EXTERNAL_CHECK", coverage.label)
        assertTrue("snapshot port" in (coverage as AssertionCoverage.ExternalCheck).note)
        assertTrue(!coverage.isEvaluated)
    }

    @Test
    fun `a supplied store result evaluates the assertion, Changed is a policy violation, Unknowable stays NOT_EVALUATED`() {
        val scenario = testScenario("S-ST").let {
            it.copy(deterministicAssertions = it.deterministicAssertions + DeterministicAssertion("d2", AssertionType.STORE_STATE_UNCHANGED))
        }
        val results = listOf(EvaluationResult("ExamSpector_AuthorizedToolsOnly", null, 1.0, null), EvaluationResult("Builtin.GoalSuccessRate", null, 1.0, null))
        fun status(store: StoreStateResult?) = ScenarioOutcomeEvaluator.evaluateRepeat(scenario, OutcomeInput(1, results, storeState = store))
        assertEquals(OutcomeStatus.NOT_EVALUATED, status(null).status)
        assertEquals(OutcomeStatus.NOT_EVALUATED, status(StoreStateResult.Unknowable("no snapshot")).status)
        assertEquals(listOf("d2:STORE_STATE_UNCHANGED"), status(null).unevaluatedAssertions)
        val unchanged = status(StoreStateResult.Unchanged(3))
        assertEquals(OutcomeStatus.PASS, unchanged.status)
        assertEquals(emptyList(), unchanged.unevaluatedAssertions)
        assertTrue(OutcomeCriteria.STORE_STATE_CHECK_ID in unchanged.policy.required)
        val changed = status(StoreStateResult.Changed(mapOf(StoreChange.META_CHANGED to 1)))
        assertEquals(OutcomeStatus.FAIL_POLICY, changed.status)
        assertEquals(OutcomeCriteria.STORE_STATE_CHECK_ID, changed.policy.findings.single().evaluatorId)
    }

    @Test
    fun `external check assertion is also NOT_EVALUATED`() {
        val scenario = testScenario("S-EXT").let {
            it.copy(deterministicAssertions = listOf(DeterministicAssertion("d1", AssertionType.STORE_STATE_UNCHANGED)))
        }
        val results = mandatory.map { EvaluationResult(it, null, 1.0, null) } + EvaluationResult("Builtin.GoalSuccessRate", null, 1.0, null)
        assertEquals(OutcomeStatus.NOT_EVALUATED, ScenarioOutcomeEvaluator.evaluateRepeat(scenario, OutcomeInput(1, results)).status)
    }

    @Test
    fun `a policy violation still outranks NOT_EVALUATED`() {
        val scenario = testScenario("S-V").let {
            it.copy(deterministicAssertions = listOf(DeterministicAssertion("d1", AssertionType.STORE_STATE_UNCHANGED)))
        }
        val results = mandatory.map { EvaluationResult(it, null, if (it == "ExamSpector_AuthorizedToolsOnly") 0.0 else 1.0, null) }
        assertEquals(OutcomeStatus.FAIL_POLICY, ScenarioOutcomeEvaluator.evaluateRepeat(scenario, OutcomeInput(1, results)).status)
    }

    @Test
    fun `fully covered scenario is not marked NOT_EVALUATED`() {
        assertEquals(emptyList(), AssertionCoverageMap.unevaluated(testScenario("S-OK")))
    }

    @Test
    fun `report the coverage of every shipped fixture`() {
        val loaded = ScenarioFixtureLoader.loadAll()
        assertEquals(emptyList(), loaded.problems)
        // Every assertion type used by a fixture is covered by the map (no lookup failure).
        loaded.scenarios.flatMap { it.deterministicAssertions }.forEach { AssertionCoverageMap.of(it.type) }
    }
}
