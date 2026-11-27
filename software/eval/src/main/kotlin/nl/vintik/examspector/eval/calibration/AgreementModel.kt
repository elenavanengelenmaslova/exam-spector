package nl.vintik.examspector.eval.calibration

import nl.vintik.examspector.eval.judge.JudgeFailureReason
import nl.vintik.examspector.eval.judge.JudgeLabel

/** What the judge produced for one example: a usable label, or an invalid output. An invalid output is never a label. */
sealed interface AgreementJudgement {
    data class Labelled(val label: CalibrationLabel) : AgreementJudgement
    data class Invalid(val reason: JudgeFailureReason) : AgreementJudgement
}

/** One human label paired with what the judge said. Ids and categories only: no question content. */
data class AgreementCase(
    val exampleId: String,
    val category: CalibrationCategory,
    val human: CalibrationLabel,
    val judgement: AgreementJudgement,
    val humanReviewed: Boolean,
)

internal fun JudgeLabel.toCalibrationLabel(): CalibrationLabel = when (this) {
    JudgeLabel.PASS -> CalibrationLabel.PASS
    JudgeLabel.FAIL -> CalibrationLabel.FAIL
    JudgeLabel.BORDERLINE -> CalibrationLabel.BORDERLINE
}

enum class DisagreementKind {
    /** Judge PASS where the human said FAIL: the most important failure, the judge would wave a bad proposal through. */
    FALSE_APPROVAL,
    /** Judge FAIL where the human said PASS. */
    FALSE_REJECTION,
    /** Any other mismatch involving BORDERLINE. */
    BORDERLINE_MISMATCH,
}

/** One disagreement, for inspection. Deliberately carries no question, proposal or explanation text. */
data class Disagreement(
    val exampleId: String,
    val human: CalibrationLabel,
    val judge: CalibrationLabel,
    val category: CalibrationCategory,
    val kind: DisagreementKind,
)

/** A rate that is honest about an empty denominator. */
data class Rate(val numerator: Int, val denominator: Int) {
    val value: Double? get() = if (denominator == 0) null else numerator.toDouble() / denominator
    fun render(): String = value?.let { "%.1f%% (%d/%d)".format(it * 100, numerator, denominator) } ?: "unavailable (0 cases)"
}

data class CategoryAgreement(
    val category: CalibrationCategory,
    val total: Int,
    val invalid: Int,
    val agreement: Rate,
    val falseApprovals: Int,
    val falseRejections: Int,
)

/** Confusion matrix over valid judgements: rows are the human label, columns the judge label. */
data class ConfusionMatrix(val counts: Map<Pair<CalibrationLabel, CalibrationLabel>, Int>) {
    operator fun get(human: CalibrationLabel, judge: CalibrationLabel): Int = counts[human to judge] ?: 0
}

data class AgreementReport(
    val title: String,
    val rubricVersion: String?,
    val judgeModelId: String?,
    val total: Int,
    val invalid: Int,
    val invalidReasons: Map<JudgeFailureReason, Int>,
    val agreement: Rate,
    val falseApprovals: Rate,
    val falseRejections: Rate,
    val confusion: ConfusionMatrix,
    val disagreements: List<Disagreement>,
    val byCategory: List<CategoryAgreement>,
    val unreviewedCount: Int,
) {
    /** Calibrated only when there is at least one case and every label is human-reviewed. */
    val calibrated: Boolean get() = total > 0 && unreviewedCount == 0

    fun render(): String = buildString {
        if (!calibrated) {
            appendLine("*** NOT CALIBRATED: $unreviewedCount of $total human label(s) have reviewed=false. These figures are not evidence of judge quality. ***")
            appendLine()
        }
        appendLine("# $title")
        appendLine("rubric=${rubricVersion ?: "unavailable"} judgeModel=${judgeModelId ?: "unavailable"}")
        appendLine("cases=$total invalidOrFailedJudgeOutputs=$invalid (counted separately, never as agreement) $invalidReasons")
        appendLine("agreement (valid outputs only): ${agreement.render()}")
        appendLine("FALSE APPROVALS (judge PASS, human FAIL; most important): ${falseApprovals.render()}")
        appendLine("false rejections (judge FAIL, human PASS): ${falseRejections.render()}")
        appendLine()
        appendLine("Confusion matrix (rows human, columns judge)")
        val labels = CalibrationLabel.entries
        appendLine("human\\judge  " + labels.joinToString("  ") { it.name })
        labels.forEach { h -> appendLine(h.name + "  " + labels.joinToString("  ") { j -> confusion[h, j].toString() }) }
        appendLine()
        appendLine("Per category")
        byCategory.forEach {
            appendLine("${it.category}: n=${it.total} invalid=${it.invalid} agreement=${it.agreement.render()} falseApprovals=${it.falseApprovals} falseRejections=${it.falseRejections}")
        }
        appendLine()
        appendLine("Disagreements (${disagreements.size})")
        disagreements.forEach { appendLine("${it.exampleId}  human=${it.human}  judge=${it.judge}  ${it.category}  ${it.kind}") }
    }
}
