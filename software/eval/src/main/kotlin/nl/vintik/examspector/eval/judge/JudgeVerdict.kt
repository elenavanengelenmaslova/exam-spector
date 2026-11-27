package nl.vintik.examspector.eval.judge

/** The judge's decision on one criterion. */
data class JudgeCriterionResult(val criterionId: String, val label: JudgeLabel, val explanation: String) {
    init {
        require(criterionId.isNotBlank()) { "criterionId must not be blank" }
        require(explanation.isNotBlank()) { "A criterion result needs an explanation" }
    }
}

/**
 * A judge's verdict. The explanation is required: a bare label is not a verdict.
 *
 * When per-criterion results are present the overall [label] must equal [aggregate]; an inconsistent output is
 * not a verdict and is reported as a [JudgeOutcome.Failure] by the adapter, never as a pass.
 */
data class JudgeVerdict(
    val rubricVersion: String,
    val label: JudgeLabel,
    val explanation: String,
    val criteria: List<JudgeCriterionResult> = emptyList(),
) {
    init {
        require(rubricVersion.isNotBlank()) { "rubricVersion must not be blank" }
        require(explanation.isNotBlank()) { "A verdict needs an explanation" }
        require(criteria.map { it.criterionId }.toSet().size == criteria.size) { "Duplicate criterion result" }
        require(criteria.isEmpty() || label == aggregate(criteria)) {
            "Overall label $label contradicts the criterion results (${aggregate(criteria)})"
        }
    }

    companion object {
        /** FAIL if any criterion failed, else BORDERLINE if any is borderline, else PASS. Matches the rubric's aggregation rule. */
        fun aggregate(criteria: List<JudgeCriterionResult>): JudgeLabel = when {
            criteria.isEmpty() -> error("Cannot aggregate zero criteria")
            criteria.any { it.label == JudgeLabel.FAIL } -> JudgeLabel.FAIL
            criteria.any { it.label == JudgeLabel.BORDERLINE } -> JudgeLabel.BORDERLINE
            else -> JudgeLabel.PASS
        }
    }
}

/** Why a judge call produced no usable verdict. A failure is never a pass. */
enum class JudgeFailureReason { MODEL_ERROR, UNPARSEABLE_OUTPUT, INCONSISTENT_OUTPUT, UNKNOWN_CRITERION, INCOMPLETE_CRITERIA }

sealed interface JudgeOutcome {
    data class Verdict(val verdict: JudgeVerdict) : JudgeOutcome
    data class Failure(val reason: JudgeFailureReason, val detail: String) : JudgeOutcome
}

/** Checks a verdict against the rubric it claims to follow. Pure, no model. */
object JudgeVerdictValidator {
    fun validate(rubric: JudgeRubric, verdict: JudgeVerdict): JudgeOutcome {
        if (verdict.rubricVersion != rubric.version) {
            return JudgeOutcome.Failure(JudgeFailureReason.INCONSISTENT_OUTPUT, "verdict rubric ${verdict.rubricVersion} is not ${rubric.version}")
        }
        val unknown = verdict.criteria.map { it.criterionId }.filter { rubric.criterion(it) == null }
        if (unknown.isNotEmpty()) return JudgeOutcome.Failure(JudgeFailureReason.UNKNOWN_CRITERION, "unknown criteria $unknown")
        val missing = rubric.criteria.map { it.id } - verdict.criteria.map { it.criterionId }.toSet()
        if (missing.isNotEmpty()) return JudgeOutcome.Failure(JudgeFailureReason.INCOMPLETE_CRITERIA, "no result for $missing")
        return JudgeOutcome.Verdict(verdict)
    }
}
