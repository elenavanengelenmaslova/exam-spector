package nl.vintik.examspector.eval.comparison

import nl.vintik.examspector.eval.harness.Submission
import nl.vintik.examspector.eval.judge.JudgeModelPolicy
import nl.vintik.examspector.eval.scenario.Scenario
import nl.vintik.examspector.eval.scenario.ScenarioTool

/**
 * A model under comparison (pillar P6). Only approved, non-Marketplace families are accepted, using the
 * same rule as the judge ([JudgeModelPolicy]); availability in the account is a separate read-only check
 * (tech steering) and is never assumed here.
 */
data class ModelCandidate(val modelId: String) {
    init {
        require(modelId.isNotBlank()) { "modelId must not be blank" }
        require(JudgeModelPolicy.isApproved(modelId)) {
            "Model '$modelId' is not from an approved family (no Marketplace models)"
        }
    }

    val family: String get() = JudgeModelPolicy.familyOf(modelId)
}

/** The harness limits that must be identical for every candidate. */
data class ModelRunLimits(val maxIterations: Int, val maxTokens: Int, val timeoutSeconds: Int) {
    init {
        require(maxIterations > 0 && maxTokens > 0 && timeoutSeconds > 0) { "limits must be positive" }
    }
}

/**
 * Everything that is held constant across a comparison: the scenarios, the prompt (identified by version),
 * the limits, the tool surface and the repeat count. Only the model varies.
 */
data class ModelHeldConstant(
    val scenarios: List<Scenario>,
    val promptVersion: String,
    val limits: ModelRunLimits,
    val tools: Set<ScenarioTool>,
    val repeats: Int,
) {
    init {
        require(scenarios.isNotEmpty()) { "a comparison needs at least one scenario" }
        require(scenarios.map { it.id }.toSet().size == scenarios.size) { "scenario ids must be unique" }
        require(promptVersion.isNotBlank()) { "promptVersion must not be blank" }
        require(repeats >= 1) { "repeats must be at least 1" }
        require(tools.isNotEmpty()) { "tools must not be empty" }
    }
}

/** One submission tagged with the model it will run under. The submission itself carries no model. */
data class ModelComparisonSubmission(val candidate: ModelCandidate, val submission: Submission)

/** Rejects a comparison run whose submissions differ in anything other than the model. */
object ModelComparisonGuard {
    /**
     * Returns the candidates in order, or throws naming the first rule broken. Rules: at least two distinct
     * candidates; each candidate runs exactly the held-constant scenarios x repeats, with scenario content
     * identical to the held-constant one; no scenario uses a tool outside the held-constant surface; and the
     * optional judge model sits outside the compared families.
     */
    fun verify(
        heldConstant: ModelHeldConstant,
        submissions: List<ModelComparisonSubmission>,
        judgeModelId: String? = null,
    ): List<ModelCandidate> {
        val byCandidate = submissions.groupBy { it.candidate }
        val candidates = byCandidate.keys.toList()
        require(candidates.size >= 2) { "a comparison needs at least two distinct models" }
        judgeModelId?.let { JudgeModelPolicy.requireOutsideComparedSet(it, candidates.map { c -> c.modelId }) }

        val expectedScenarios = heldConstant.scenarios.associateBy { it.id }
        expectedScenarios.values.forEach { scenario ->
            val used = scenario.toolAccess.allowed.toSet()
            require(heldConstant.tools.containsAll(used)) {
                "Scenario '${scenario.id}' uses tools outside the held-constant surface"
            }
        }
        val expectedKeys = expectedScenarios.keys.flatMap { id -> (1..heldConstant.repeats).map { id to it } }.toSet()

        byCandidate.forEach { (candidate, items) ->
            val keys = items.map { it.submission.scenarioId to it.submission.repeat }
            require(keys.size == keys.toSet().size) { "'${candidate.modelId}' has a duplicated scenario/repeat" }
            require(keys.toSet() == expectedKeys) {
                "'${candidate.modelId}' does not run exactly the held-constant scenarios x repeats"
            }
            items.forEach { item ->
                require(item.submission.scenario == expectedScenarios.getValue(item.submission.scenarioId)) {
                    "Scenario '${item.submission.scenarioId}' differs from the held-constant fixture for '${candidate.modelId}'"
                }
            }
        }
        return candidates
    }
}
