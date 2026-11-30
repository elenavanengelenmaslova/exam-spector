package nl.vintik.examspector.eval.judge

/** The judge's decision on one criterion. NOT_APPLICABLE is possible here, never on the overall [JudgeVerdict.label]. */
data class JudgeCriterionResult(val criterionId: String, val label: JudgeCriterionLabel, val explanation: String) {
    init {
        require(criterionId.isNotBlank()) { "criterionId must not be blank" }
        require(explanation.isNotBlank()) { "A criterion result needs an explanation" }
    }
}

/**
 * A judge's verdict. The explanation is required: a bare label is not a verdict.
 *
 * When per-criterion results are present the overall [label] must equal [aggregate]; an inconsistent output is
 * not a verdict and is reported as a [JudgeOutcome.Failure] by the adapter, never as a pass. The overall label is a
 * [JudgeLabel], so it can never be NOT_APPLICABLE; a result list where every criterion is NOT_APPLICABLE rates
 * nothing and is rejected.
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
        require(criteria.isEmpty() || criteria.any { it.label != JudgeCriterionLabel.NOT_APPLICABLE }) {
            "Every criterion is NOT_APPLICABLE: there is nothing to rate"
        }
        require(criteria.isEmpty() || label == aggregate(criteria)) {
            "Overall label $label contradicts the criterion results (${aggregate(criteria)})"
        }
    }

    companion object {
        /** The rubric's aggregation rule over criterion results. See [aggregateLabels]. */
        fun aggregate(criteria: List<JudgeCriterionResult>): JudgeLabel = aggregateLabels(criteria.map { it.label })

        /**
         * FAIL if any criterion failed, else BORDERLINE if any is borderline, else PASS. NOT_APPLICABLE criteria are
         * left out; zero criteria, or only NOT_APPLICABLE ones, cannot be aggregated (a bug in the caller).
         */
        fun aggregateLabels(labels: Collection<JudgeCriterionLabel>): JudgeLabel {
            require(labels.isNotEmpty()) { "Cannot aggregate zero criteria" }
            val applicable = labels.mapNotNull { it.overall }
            require(applicable.isNotEmpty()) { "Cannot aggregate: every criterion is NOT_APPLICABLE" }
            return when {
                JudgeLabel.FAIL in applicable -> JudgeLabel.FAIL
                JudgeLabel.BORDERLINE in applicable -> JudgeLabel.BORDERLINE
                else -> JudgeLabel.PASS
            }
        }
    }
}

/** Why a judge call produced no usable verdict. A failure is never a pass. */
enum class JudgeFailureReason {
    MODEL_ERROR,
    UNPARSEABLE_OUTPUT,
    INCONSISTENT_OUTPUT,
    UNKNOWN_CRITERION,
    INCOMPLETE_CRITERIA,

    /** NOT_APPLICABLE on a criterion whose rubric does not allow it (every criterion of v1 and v2). */
    NOT_APPLICABLE_NOT_ALLOWED,
}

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
        val notAllowed = verdict.criteria
            .filter { it.label == JudgeCriterionLabel.NOT_APPLICABLE && rubric.criterion(it.criterionId)?.allowsNotApplicable != true }
            .map { it.criterionId }
        if (notAllowed.isNotEmpty()) {
            return JudgeOutcome.Failure(
                JudgeFailureReason.NOT_APPLICABLE_NOT_ALLOWED,
                "${rubric.version} does not allow NOT_APPLICABLE for $notAllowed",
            )
        }
        val missing = rubric.criteria.map { it.id } - verdict.criteria.map { it.criterionId }.toSet()
        if (missing.isNotEmpty()) return JudgeOutcome.Failure(JudgeFailureReason.INCOMPLETE_CRITERIA, "no result for $missing")
        return JudgeOutcome.Verdict(verdict)
    }
}
