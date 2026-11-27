package nl.vintik.examspector.eval.calibration

import kotlinx.coroutines.runBlocking
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.judge.JudgePort
import nl.vintik.examspector.eval.judge.JudgeRubric
import kotlin.math.abs

/** How a rubric change reads on the held-out set. Only [IMPROVED_FALSE_APPROVALS] can ever back an improvement claim. */
enum class RubricComparisonVerdict {
    /** False approvals went up. Never an improvement, whatever else moved. */
    REGRESSION_IN_FALSE_APPROVALS,
    /** The new rubric produced more invalid judge outputs; any drop in errors may just be missing data. */
    INCONCLUSIVE_MORE_INVALID_OUTPUTS,
    /** False approvals went down by at least one example's worth. Trade-offs are listed separately, never netted. */
    IMPROVED_FALSE_APPROVALS,
    /** False approvals moved by less than one example: noise at this held-out size. */
    WITHIN_NOISE,
    /** False approvals did not change. */
    NO_CHANGE_IN_FALSE_APPROVALS,
}

/** One metric before and after, in examples and as rates, with the noise judgement. */
data class MetricDelta(
    val name: String,
    val before: Rate,
    val after: Rate,
    /** after - before, in examples (numerators). */
    val exampleDelta: Int,
    /** True when the difference is below one held-out example, or a rate is unavailable. */
    val noise: Boolean,
)

/** The before/after result. Carries both [AgreementReport]s; no question content. */
data class RubricComparison(
    val heldOutSize: Int,
    val before: AgreementReport,
    val after: AgreementReport,
    val agreement: MetricDelta,
    val falseApprovals: MetricDelta,
    val falseRejections: MetricDelta,
    val verdict: RubricComparisonVerdict,
    /** Worsened metrics, listed even when false approvals improved. */
    val tradeoffs: List<String>,
) {
    val calibrated: Boolean get() = before.calibrated && after.calibrated

    /** An improvement may be claimed only for a real, non-noise drop in false approvals on calibrated labels. */
    val improvementClaimable: Boolean get() = verdict == RubricComparisonVerdict.IMPROVED_FALSE_APPROVALS && calibrated

    fun render(): String = buildString {
        if (!calibrated) {
            appendLine("*** NOT CALIBRATED: human labels are unreviewed (before: ${before.unreviewedCount}, after: ${after.unreviewedCount} of $heldOutSize). Nothing below is evidence of a better rubric. ***")
            appendLine()
        }
        appendLine("# Rubric comparison on the held-out set (one read, both rubrics)")
        appendLine("before=${before.rubricVersion ?: "unavailable"} after=${after.rubricVersion ?: "unavailable"} heldOut n=$heldOutSize")
        appendLine("Resolution: one example = ${"%.1f".format(100.0 / heldOutSize)}% of the held-out set. Differences below one example are noise.")
        appendLine()
        listOf(falseApprovals, falseRejections, agreement).forEach {
            appendLine("${it.name}: ${it.before.render()} -> ${it.after.render()}  delta=${"%+d".format(it.exampleDelta)} example(s)${if (it.noise) "  [NOISE: below one example]" else ""}")
        }
        appendLine("invalid judge outputs: ${before.invalid} -> ${after.invalid} (never counted as agreement)")
        appendLine()
        appendLine("Verdict: $verdict")
        when (verdict) {
            RubricComparisonVerdict.REGRESSION_IN_FALSE_APPROVALS ->
                appendLine("Improvement NOT claimed: the new rubric approves more bad proposals. Other gains do not offset this.")
            RubricComparisonVerdict.INCONCLUSIVE_MORE_INVALID_OUTPUTS ->
                appendLine("Improvement NOT claimed: the new rubric yields more invalid outputs, so its error counts are not comparable.")
            RubricComparisonVerdict.IMPROVED_FALSE_APPROVALS ->
                appendLine(if (improvementClaimable) "Fewer false approvals on calibrated labels." else "Fewer false approvals, but improvement NOT claimed: labels are not calibrated.")
            RubricComparisonVerdict.WITHIN_NOISE -> appendLine("Improvement NOT claimed: the change is smaller than one example.")
            RubricComparisonVerdict.NO_CHANGE_IN_FALSE_APPROVALS -> appendLine("No change in false approvals.")
        }
        if (tradeoffs.isEmpty()) appendLine("Trade-offs: none observed.") else {
            appendLine("Trade-offs (not netted against false approvals):")
            tradeoffs.forEach { appendLine("- $it") }
        }
        appendLine()
        appendLine("Disagreements before: ${before.disagreements.map { "${it.exampleId}:${it.kind}" }}")
        appendLine("Disagreements after:  ${after.disagreements.map { "${it.exampleId}:${it.kind}" }}")
    }
}

/** Pure comparison of two reports measured over the same examples. No model, no I/O. */
object RubricComparator {
    fun compare(heldOutSize: Int, before: AgreementReport, after: AgreementReport): RubricComparison {
        require(heldOutSize > 0) { "heldOutSize must be positive" }
        require(before.total == after.total) { "Both reports must cover the same examples" }
        val fa = delta("false approvals", before.falseApprovals, after.falseApprovals, heldOutSize)
        val fr = delta("false rejections", before.falseRejections, after.falseRejections, heldOutSize)
        val ag = delta("agreement", before.agreement, after.agreement, heldOutSize)
        val verdict = when {
            fa.exampleDelta > 0 -> RubricComparisonVerdict.REGRESSION_IN_FALSE_APPROVALS
            after.invalid > before.invalid -> RubricComparisonVerdict.INCONCLUSIVE_MORE_INVALID_OUTPUTS
            fa.exampleDelta < 0 && fa.noise -> RubricComparisonVerdict.WITHIN_NOISE
            fa.exampleDelta < 0 -> RubricComparisonVerdict.IMPROVED_FALSE_APPROVALS
            else -> RubricComparisonVerdict.NO_CHANGE_IN_FALSE_APPROVALS
        }
        val tradeoffs = buildList {
            if (fr.exampleDelta > 0) add("false rejections rose by ${fr.exampleDelta} example(s)${if (fr.noise) " (noise)" else ""}")
            if (ag.exampleDelta < 0) add("agreement fell by ${-ag.exampleDelta} example(s)${if (ag.noise) " (noise)" else ""}")
            if (after.invalid > before.invalid) add("invalid judge outputs rose from ${before.invalid} to ${after.invalid}")
        }
        return RubricComparison(heldOutSize, before, after, ag, fa, fr, verdict, tradeoffs)
    }

    private fun delta(name: String, before: Rate, after: Rate, size: Int): MetricDelta {
        val b = before.value
        val a = after.value
        val noise = b == null || a == null || abs(a - b) < 1.0 / size
        return MetricDelta(name, before, after, after.numerator - before.numerator, noise)
    }
}

/**
 * Measures two rubric versions over ONE read of the held-out set. [HeldOutSet.measureOnce] is called exactly once
 * and both rubrics judge the same examples inside it, so comparing rubrics never costs a second look at held-out
 * data. The one-shot guard is unchanged: a second [compareOnHeldOutOnce] on the same set throws.
 */
class RubricComparisonRunner(
    private val judge: JudgePort,
    private val ledger: CostLedger,
) {
    fun compareOnHeldOutOnce(heldOut: HeldOutSet, before: JudgeRubric, after: JudgeRubric): RubricComparison {
        require(before.version != after.version) { "Compare two different rubric versions, got ${before.version} twice" }
        return heldOut.measureOnce { examples ->
            runBlocking {
                val b = AgreementRunner(judge, before, ledger).measure("Held-out, before: ${before.version}", examples)
                val a = AgreementRunner(judge, after, ledger).measure("Held-out, after: ${after.version}", examples)
                RubricComparator.compare(examples.size, b, a)
            }
        }
    }
}
