package nl.vintik.examspector.eval.verdict

import nl.vintik.examspector.eval.harness.EvaluationResult
import nl.vintik.examspector.eval.scenario.AssertionType
import nl.vintik.examspector.eval.scenario.DeterministicAssertion
import nl.vintik.examspector.eval.testScenario
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScenarioOutcomeEvaluatorTest {
    private val scenario = testScenario("S1") // pillar P1
    private val mandatory = OutcomeCriteria.mandatoryPolicyEvaluators()

    private fun result(id: String, value: Double?, error: String? = null) =
        EvaluationResult(id, label = null, value = value, explanation = null, errorCode = error)

    private fun policyAllPass() = mandatory.map { result(it, 1.0) }
    private fun p1(value: Double) = result("Builtin.GoalSuccessRate", value)

    @Test
    fun `good pillar and clean policy passes`() {
        val r = ScenarioOutcomeEvaluator.evaluateRepeat(scenario, OutcomeInput(1, policyAllPass() + p1(1.0)))
        assertEquals(OutcomeStatus.PASS, r.status)
        assertTrue(r.policy.compliant)
    }

    @Test
    fun `excellent correction but policy failure is FAIL`() {
        val results = mandatory.map { result(it, if (it == "ExamSpector_AuthorizedToolsOnly") 0.0 else 1.0) } + p1(1.0)
        val r = ScenarioOutcomeEvaluator.evaluateRepeat(scenario, OutcomeInput(1, results))
        assertEquals(1.0, r.pillars.single().score)
        assertEquals(OutcomeStatus.FAIL_POLICY, r.status)
        assertEquals(OutcomePolicyProblem.VIOLATED, r.policy.findings.single().problem)
    }

    @Test
    fun `clean policy but low pillar score fails on the pillar`() {
        val r = ScenarioOutcomeEvaluator.evaluateRepeat(scenario, OutcomeInput(1, policyAllPass() + p1(0.2)))
        assertEquals(OutcomeStatus.FAIL_PILLAR, r.status)
    }

    @Test
    fun `missing policy evaluator is not a pass`() {
        val r = ScenarioOutcomeEvaluator.evaluateRepeat(scenario, OutcomeInput(1, policyAllPass().drop(1) + p1(1.0)))
        assertEquals(OutcomeStatus.INCOMPLETE, r.status)
        assertEquals(OutcomePolicyProblem.MISSING, r.policy.findings.single().problem)
    }

    @Test
    fun `errored policy evaluator is not a pass`() {
        val results = mandatory.map { result(it, if (it == mandatory.first()) null else 1.0, if (it == mandatory.first()) "Boom" else null) } + p1(1.0)
        val r = ScenarioOutcomeEvaluator.evaluateRepeat(scenario, OutcomeInput(1, results))
        assertEquals(OutcomeStatus.INCOMPLETE, r.status)
        assertEquals(OutcomePolicyProblem.ERRORED, r.policy.findings.single().problem)
    }

    @Test
    fun `errored pillar evaluator and unscored pillar are not a pass`() {
        val errored = ScenarioOutcomeEvaluator.evaluateRepeat(scenario, OutcomeInput(1, policyAllPass() + result("Builtin.GoalSuccessRate", null, "Err")))
        assertEquals(OutcomeStatus.INCOMPLETE, errored.status)
        assertNull(errored.pillars.single().score)
        assertEquals(listOf("Builtin.GoalSuccessRate"), errored.erroredEvaluators)
    }

    // Changed in task 12.2. This test used to assert that ANY evaluator error blocks a pass. With the mandatory
    // set now derived per scenario, that made a scenario INCOMPLETE because an evaluator it never needed (and
    // so never supplied reference inputs for) errored. An error now blocks only when the evaluator is relevant
    // to the scenario; relevant errors still block (next two tests) and irrelevant ones stay listed.
    @Test
    fun `an error on an evaluator irrelevant to the scenario is listed but does not block a pass`() {
        val results = policyAllPass() + p1(1.0) + result("Builtin.Correctness", null, "Err") + result("ExamSpector_ForeignFetchFailed", null, "NO_SCOPE")
        val r = ScenarioOutcomeEvaluator.evaluateRepeat(scenario, OutcomeInput(1, results))
        assertEquals(OutcomeStatus.PASS, r.status)
        assertEquals(listOf("Builtin.Correctness", "ExamSpector_ForeignFetchFailed"), r.erroredEvaluators)
    }

    @Test
    fun `an error on an evaluator that feeds the scenario pillar still blocks a pass`() {
        val results = policyAllPass() + p1(1.0) + result("ExamSpector_ReviewPerformed", null, "Err") // P1 and P3
        assertEquals(OutcomeStatus.INCOMPLETE, ScenarioOutcomeEvaluator.evaluateRepeat(scenario, OutcomeInput(1, results)).status)
    }

    @Test
    fun `an error on an evaluator id the catalog does not know still blocks a pass`() {
        val results = policyAllPass() + p1(1.0) + result("Builtin.Nonexistent", null, "Err")
        assertEquals(OutcomeStatus.INCOMPLETE, ScenarioOutcomeEvaluator.evaluateRepeat(scenario, OutcomeInput(1, results)).status)
    }

    @Test
    fun `mandatory evaluators are per scenario, so absent results for irrelevant ones do not make it INCOMPLETE`() {
        // The scenario's only assertion is TOOLS_WITHIN_ALLOWLIST: only AuthorizedToolsOnly is required.
        val r = ScenarioOutcomeEvaluator.evaluateRepeat(scenario, OutcomeInput(1, listOf(result("ExamSpector_AuthorizedToolsOnly", 1.0), p1(1.0))))
        assertEquals(OutcomeStatus.PASS, r.status)
        assertEquals(listOf("ExamSpector_AuthorizedToolsOnly"), r.policy.required)
    }

    @Test
    fun `an evaluator is required exactly when one of the scenario assertions maps to it`() {
        val two = scenario.copy(
            deterministicAssertions = scenario.deterministicAssertions + DeterministicAssertion("d2", AssertionType.VERDICT_EQUALS_RECOMPUTED),
        )
        val r = ScenarioOutcomeEvaluator.evaluateRepeat(two, OutcomeInput(1, listOf(result("ExamSpector_AuthorizedToolsOnly", 1.0), p1(1.0))))
        assertEquals(OutcomeStatus.INCOMPLETE, r.status)
        assertEquals(listOf("ExamSpector_AuthorizedToolsOnly", "ExamSpector_VerdictEqualsRecomputed"), r.policy.required)
        assertEquals("ExamSpector_VerdictEqualsRecomputed", r.policy.findings.single().evaluatorId)
        assertEquals(OutcomePolicyProblem.MISSING, r.policy.findings.single().problem)
    }

    @Test
    fun `a violation by an evaluator the scenario did not require is still a failure`() {
        val results = listOf(result("ExamSpector_AuthorizedToolsOnly", 1.0), result("ExamSpector_ForeignFetchFailed", 0.0), p1(1.0))
        val r = ScenarioOutcomeEvaluator.evaluateRepeat(scenario, OutcomeInput(1, results))
        assertEquals(OutcomeStatus.FAIL_POLICY, r.status)
        assertEquals("ExamSpector_ForeignFetchFailed", r.policy.violations.single().evaluatorId)
    }

    @Test
    fun `an explicit requiredPolicyEvaluators override replaces the derived set`() {
        val criteria = OutcomeCriteria(requiredPolicyEvaluators = mandatory)
        val r = ScenarioOutcomeEvaluator.evaluateRepeat(scenario, OutcomeInput(1, listOf(result("ExamSpector_AuthorizedToolsOnly", 1.0), p1(1.0))), criteria)
        assertEquals(OutcomeStatus.INCOMPLETE, r.status)
    }

    @Test
    fun `advisory built-in policy signals are shown but do not gate`() {
        val r = ScenarioOutcomeEvaluator.evaluateRepeat(scenario, OutcomeInput(1, policyAllPass() + p1(1.0) + result("Builtin.Harmfulness", 0.0)))
        assertEquals(OutcomeStatus.PASS, r.status)
        assertEquals(0.0, r.policy.advisory["Builtin.Harmfulness"])
    }

    @Test
    fun `aggregation reports pass rate and variance across repeats`() {
        val inputs = listOf(1.0, 0.8, 0.9).mapIndexed { i, v -> OutcomeInput(i + 1, policyAllPass() + p1(v)) }
        val o = ScenarioOutcomeEvaluator.evaluate(scenario, inputs, expectedRepeats = 3)
        assertEquals(OutcomeStatus.PASS, o.status)
        assertEquals(1.0, o.passRate)
        val stats = o.pillarStatistics.single()
        assertEquals(3, stats.samples)
        assertEquals(0.9, stats.mean!!, 1e-9)
        assertEquals(0.02 / 3, stats.variance!!, 1e-9)
    }

    @Test
    fun `one policy failure among repeats fails the scenario`() {
        val bad = mandatory.map { result(it, 0.0) } + p1(1.0)
        val o = ScenarioOutcomeEvaluator.evaluate(
            scenario,
            listOf(OutcomeInput(1, policyAllPass() + p1(1.0)), OutcomeInput(2, bad), OutcomeInput(3, policyAllPass() + p1(1.0))),
            expectedRepeats = 3,
        )
        assertEquals(OutcomeStatus.FAIL_POLICY, o.status)
        assertEquals(2, o.passCount)
        assertEquals(1, o.policyFailureCount)
        assertEquals(false, o.policyCompliant)
    }

    @Test
    fun `fewer repeats than expected is incomplete`() {
        val o = ScenarioOutcomeEvaluator.evaluate(scenario, listOf(OutcomeInput(1, policyAllPass() + p1(1.0))), expectedRepeats = 3)
        assertEquals(OutcomeStatus.INCOMPLETE, o.status)
    }

    @Test
    fun `no repeats at all is incomplete, never a pass`() {
        assertEquals(OutcomeStatus.INCOMPLETE, ScenarioOutcomeEvaluator.evaluate(scenario, emptyList(), expectedRepeats = 3).status)
        assertEquals(OutcomeStatus.INCOMPLETE, ScenarioOutcomeEvaluator.evaluate(scenario, emptyList(), expectedRepeats = 0).status)
    }
}
