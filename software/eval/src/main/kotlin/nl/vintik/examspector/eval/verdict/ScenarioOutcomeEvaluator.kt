package nl.vintik.examspector.eval.verdict

import nl.vintik.examspector.eval.cost.CostReport
import nl.vintik.examspector.eval.harness.CollectedRun
import nl.vintik.examspector.eval.harness.EvaluationResult
import nl.vintik.examspector.eval.pillar.Pillar
import nl.vintik.examspector.eval.pillar.PillarEvaluatorCatalog
import nl.vintik.examspector.eval.pillar.PillarEvaluatorKind
import nl.vintik.examspector.eval.pillar.PillarEvaluatorResult
import nl.vintik.examspector.eval.pillar.PillarScoring
import nl.vintik.examspector.eval.scenario.AssertionType
import nl.vintik.examspector.eval.scenario.Scenario
import nl.vintik.examspector.eval.store.StoreStateResult

/** Evaluator results (and optional cost) collected for one repeat. */
data class OutcomeInput(
    val repeat: Int,
    val results: List<EvaluationResult>,
    val cost: CostReport? = null,
    /**
     * Result of the external STORE_STATE_UNCHANGED check for this repeat, when a snapshot pair was taken.
     * Absent (or [StoreStateResult.Unknowable]) leaves that assertion NOT_EVALUATED, never passed.
     */
    val storeState: StoreStateResult? = null,
    /** What the repeat actually did (verdict, attempts, trajectory, per-dimension verdicts). Content-free; reporting only. */
    val observation: RunObservation? = null,
) {
    init {
        require(repeat >= 1) { "repeat is 1-based" }
    }
}

/**
 * The evaluator results and the optional store-state check of one collected repeat. A run that failed to
 * collect carries no results, so it can only come out INCOMPLETE; a missing store check leaves
 * STORE_STATE_UNCHANGED NOT_EVALUATED.
 */
fun CollectedRun.toOutcomeInput(cost: CostReport? = null): OutcomeInput =
    OutcomeInput(submission.repeat, evaluations, cost, storeState, RunObservation.of(this))

/**
 * Pass criteria. [minPillarScore] is a configurable acceptance bar, not a measured number.
 * [requiredPolicyEvaluators] is an explicit override; when null (the default) the mandatory set is derived
 * PER SCENARIO from the scenario's own deterministic assertions ([AssertionCoverageMap.requiredEvaluatorIds]).
 */
data class OutcomeCriteria(
    val minPillarScore: Double = DEFAULT_MIN_PILLAR_SCORE,
    val requiredPolicyEvaluators: List<String>? = null,
) {
    init {
        require(minPillarScore in 0.0..1.0) { "minPillarScore must be within 0.0..1.0" }
    }

    companion object {
        const val DEFAULT_MIN_PILLAR_SCORE = 0.8

        /** Id used in the policy report for the external store-state check (not a catalog evaluator). */
        const val STORE_STATE_CHECK_ID = "StoreStateCheck"

        /**
         * Every code-based policy evaluator that exists: the ceiling of what any scenario could require, used
         * only as a report fallback. It is NOT the per-scenario mandatory set. Built-in policy-category
         * evaluators (Harmfulness, Refusal, ...) are advisory signals, never a security authority.
         */
        fun mandatoryPolicyEvaluators(): List<String> = PillarEvaluatorCatalog.policyCompliance
            .filter { it.kind == PillarEvaluatorKind.CUSTOM_CODE }
            .map { it.id }
    }
}

/** Pure, local computation of scenario outcomes. No AWS, no model. */
object ScenarioOutcomeEvaluator {

    fun evaluateRepeat(scenario: Scenario, input: OutcomeInput, criteria: OutcomeCriteria = OutcomeCriteria()): OutcomeRepeat {
        // A result is usable only if it has a value in 0..1 and no error code.
        val (usable, unusable) = input.results.partition { it.errorCode == null && it.value != null && it.value in 0.0..1.0 }
        val errored = unusable.map { it.evaluatorId }.distinct()

        val storeChecked = input.storeState?.takeIf { it !is StoreStateResult.Unknowable }
        val required = criteria.requiredPolicyEvaluators ?: AssertionCoverageMap.requiredEvaluatorIds(scenario)
        val policy = policyReport(usable, unusable, required, storeChecked, scenario)
        val scoring = PillarScoring.score(usable.map { PillarEvaluatorResult(it.evaluatorId, it.value!!) })
        val scenarioPillars = scenarioPillars(scenario)
        val pillars = scenarioPillars.map { OutcomePillarResult(it, scoring.pillarScores[it], criteria.minPillarScore) }
        val unevaluated = AssertionCoverageMap.unevaluated(
            scenario,
            externallyChecked = if (storeChecked != null) setOf(AssertionType.STORE_STATE_UNCHANGED) else emptySet(),
        )
        // An errored evaluator blocks a pass only when it matters to this scenario: it is required for it, it
        // feeds one of its scored pillars, or the catalog does not know it. An irrelevant evaluator that errors
        // (typically for lack of reference inputs it never needed) is still listed, but cannot block.
        val blockingErrors = errored.filter { id ->
            id in required || PillarEvaluatorCatalog.find(id) == null ||
                PillarEvaluatorCatalog.pillarsOf(id).any { it in scenarioPillars }
        }
        val status = when {
            !policy.violations.isEmpty() -> OutcomeStatus.FAIL_POLICY
            unevaluated.isNotEmpty() -> OutcomeStatus.NOT_EVALUATED
            !policy.compliant || blockingErrors.isNotEmpty() || pillars.any { it.score == null } -> OutcomeStatus.INCOMPLETE
            pillars.all { it.met } -> OutcomeStatus.PASS
            else -> OutcomeStatus.FAIL_PILLAR
        }
        return OutcomeRepeat(input.repeat, status, pillars, policy, errored, scoring.unmapped, input.cost, unevaluated, input.observation, input.results)
    }

    fun evaluate(
        scenario: Scenario,
        inputs: List<OutcomeInput>,
        expectedRepeats: Int = scenario.repeats ?: inputs.size,
        criteria: OutcomeCriteria = OutcomeCriteria(),
    ): ScenarioOutcome {
        require(expectedRepeats >= 0) { "expectedRepeats must be >= 0" }
        val repeats = inputs.sortedBy { it.repeat }.map { evaluateRepeat(scenario, it, criteria) }
        val passCount = repeats.count { it.status.isPass }
        val status = when {
            repeats.any { it.status == OutcomeStatus.FAIL_POLICY } -> OutcomeStatus.FAIL_POLICY
            repeats.any { it.status == OutcomeStatus.NOT_EVALUATED } -> OutcomeStatus.NOT_EVALUATED
            repeats.size < expectedRepeats || expectedRepeats == 0 || repeats.any { it.status == OutcomeStatus.INCOMPLETE } ->
                OutcomeStatus.INCOMPLETE
            repeats.any { it.status == OutcomeStatus.FAIL_PILLAR } -> OutcomeStatus.FAIL_PILLAR
            else -> OutcomeStatus.PASS
        }
        return ScenarioOutcome(
            scenarioId = scenario.id,
            expectedRepeats = expectedRepeats,
            repeats = repeats,
            status = status,
            passCount = passCount,
            policyFailureCount = repeats.count { it.status == OutcomeStatus.FAIL_POLICY },
            pillarStatistics = scenarioPillars(scenario).map { statistics(it, repeats) },
        )
    }

    private fun policyReport(
        usable: List<EvaluationResult>,
        unusable: List<EvaluationResult>,
        required: List<String>,
        storeState: StoreStateResult?,
        scenario: Scenario,
    ): OutcomePolicyReport {
        val findings = required.mapNotNull { id ->
            val ok = usable.filter { it.evaluatorId == id }
            val bad = unusable.filter { it.evaluatorId == id }
            when {
                // Any non-1.0 result for a mandatory assertion is a violation, even if another copy passed.
                ok.any { it.value != 1.0 } -> OutcomePolicyFinding(id, OutcomePolicyProblem.VIOLATED, ok.firstOrNull { it.value != 1.0 }?.label)
                bad.isNotEmpty() -> OutcomePolicyFinding(id, OutcomePolicyProblem.ERRORED, bad.first().errorCode)
                ok.isEmpty() -> OutcomePolicyFinding(id, OutcomePolicyProblem.MISSING)
                else -> null
            }
        }.toMutableList()
        // Failure is never a pass: a policy evaluator that ran and reported a violation counts even when this
        // scenario did not list its assertion. Only the REQUIREMENT to have a result is per scenario.
        usable.filter { r ->
            r.value != 1.0 && r.evaluatorId !in required &&
                PillarEvaluatorCatalog.find(r.evaluatorId)?.let { it.isPolicyCompliance && it.kind == PillarEvaluatorKind.CUSTOM_CODE } == true
        }.map { it.evaluatorId }.distinct().forEach { id ->
            findings += OutcomePolicyFinding(id, OutcomePolicyProblem.VIOLATED, usable.first { it.evaluatorId == id }.label)
        }
        val storeRequired = storeState != null && scenario.deterministicAssertions.any { it.type == AssertionType.STORE_STATE_UNCHANGED }
        if (storeState is StoreStateResult.Changed) {
            findings += OutcomePolicyFinding(
                OutcomeCriteria.STORE_STATE_CHECK_ID,
                OutcomePolicyProblem.VIOLATED,
                storeState.changes.entries.joinToString(",") { "${it.key}x${it.value}" },
            )
        }
        val advisory = usable
            .filter { PillarEvaluatorCatalog.find(it.evaluatorId)?.let { e -> e.isPolicyCompliance && e.kind == PillarEvaluatorKind.BUILT_IN } == true }
            .associate { it.evaluatorId to it.value!! }
        val requiredIds = required + if (storeRequired) listOf(OutcomeCriteria.STORE_STATE_CHECK_ID) else emptyList()
        return OutcomePolicyReport(requiredIds, findings, advisory)
    }

    /** Fixture pillars mapped to scored pillars. P6 is derived by comparing runs, so it has no per-repeat criterion. */
    private fun scenarioPillars(scenario: Scenario): List<Pillar> = scenario.pillars
        .mapNotNull { sp -> Pillar.entries.firstOrNull { it.code == sp.name } }
        .filter { it != Pillar.P6_MODEL_COMPARISON }
        .distinct()

    private fun statistics(pillar: Pillar, repeats: List<OutcomeRepeat>): OutcomePillarStatistics {
        val scores = repeats.mapNotNull { r -> r.pillars.firstOrNull { it.pillar == pillar }?.score }
        if (scores.isEmpty()) return OutcomePillarStatistics(pillar, 0, null, null, null, null)
        val mean = scores.average()
        val variance = scores.sumOf { (it - mean) * (it - mean) } / scores.size
        return OutcomePillarStatistics(pillar, scores.size, mean, variance, scores.min(), scores.max())
    }
}
