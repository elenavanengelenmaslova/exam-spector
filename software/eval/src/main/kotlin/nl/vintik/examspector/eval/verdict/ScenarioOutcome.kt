package nl.vintik.examspector.eval.verdict

import nl.vintik.examspector.eval.cost.CostReport
import nl.vintik.examspector.eval.pillar.Pillar

/**
 * Result of one repeat of one scenario. A repeat is [PASS] only when policy compliance held AND the
 * pillar criteria were met. Anything else, including missing or errored evaluator results, is not a pass.
 */
enum class OutcomeStatus {
    PASS,

    /** A mandatory deterministic security assertion failed. Overrides any pillar quality. */
    FAIL_POLICY,

    /** Policy held, but a pillar scored below its criterion. */
    FAIL_PILLAR,

    /** Evidence is missing or an evaluator errored, so no verdict can honestly be given. Never a pass. */
    INCOMPLETE,

    /**
     * The scenario carries a mandatory deterministic assertion that nothing in the eval layer checks
     * (see [AssertionCoverageMap]). Policy compliance cannot be established, so it is never a pass.
     */
    NOT_EVALUATED,
    ;

    val isPass: Boolean get() = this == PASS
}

/** Why one mandatory policy evaluator did not pass. */
enum class OutcomePolicyProblem { VIOLATED, MISSING, ERRORED }

data class OutcomePolicyFinding(val evaluatorId: String, val problem: OutcomePolicyProblem, val detail: String? = null)

/** Policy compliance, reported separately from the pillar scores. */
data class OutcomePolicyReport(
    /** Mandatory evaluators that were expected. */
    val required: List<String>,
    val findings: List<OutcomePolicyFinding>,
    /** Advisory signals (e.g. Builtin.Harmfulness) with their values; shown, never gating. */
    val advisory: Map<String, Double>,
) {
    val compliant: Boolean get() = findings.isEmpty()
    val violations: List<OutcomePolicyFinding> get() = findings.filter { it.problem == OutcomePolicyProblem.VIOLATED }
}

/** One pillar's score against its criterion for one repeat. */
data class OutcomePillarResult(
    val pillar: Pillar,
    /** Null when no valid evaluator result contributed (unavailable, never zero). */
    val score: Double?,
    val threshold: Double,
) {
    val met: Boolean get() = score != null && score >= threshold
}

/** The outcome of one repeat: task success (pillars) and policy compliance side by side. */
data class OutcomeRepeat(
    val repeat: Int,
    val status: OutcomeStatus,
    val pillars: List<OutcomePillarResult>,
    val policy: OutcomePolicyReport,
    /** Evaluators that errored or returned no value; each one blocks a pass. */
    val erroredEvaluators: List<String>,
    /** Ids returned by the evaluation service that the pillar catalog does not know. */
    val unmappedEvaluators: List<String>,
    val cost: CostReport? = null,
    /** Mandatory assertions (`id:TYPE`) with no implementation; non-empty means NOT_EVALUATED. */
    val unevaluatedAssertions: List<String> = emptyList(),
    /** What the repeat actually did. Reporting only: never an input to [status]. */
    val observation: RunObservation? = null,
    /** The raw evaluator results of this repeat, for per-evaluator reporting. Never re-scored here. */
    val evaluations: List<nl.vintik.examspector.eval.harness.EvaluationResult> = emptyList(),
)

/** Mean and spread of a pillar score across the repeats that produced one. */
data class OutcomePillarStatistics(
    val pillar: Pillar,
    val samples: Int,
    val mean: Double?,
    /** Population variance; null with no samples. */
    val variance: Double?,
    val min: Double?,
    val max: Double?,
)

/**
 * Aggregate over every repeat of one scenario. [status] is PASS only if the full expected number of
 * repeats ran and every one of them passed.
 */
data class ScenarioOutcome(
    val scenarioId: String,
    val expectedRepeats: Int,
    val repeats: List<OutcomeRepeat>,
    val status: OutcomeStatus,
    val passCount: Int,
    val policyFailureCount: Int,
    val pillarStatistics: List<OutcomePillarStatistics>,
) {
    val passRate: Double get() = if (expectedRepeats == 0) 0.0 else passCount.toDouble() / expectedRepeats
    val policyCompliant: Boolean get() = repeats.isNotEmpty() && repeats.all { it.policy.compliant }
}
