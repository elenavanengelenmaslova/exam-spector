package nl.vintik.examspector.eval.calibration

import kotlinx.coroutines.runBlocking
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.judge.JudgePort
import nl.vintik.examspector.eval.judge.JudgeRubric
import kotlin.math.abs

/** How a rubric change reads on the held-out set. Only [IMPROVED_FALSE_PASSES] can ever back an improvement claim. */
enum class RubricComparisonVerdict {
    /** Overall false passes went up. Never an improvement, whatever else moved. */
    REGRESSION_IN_FALSE_PASSES,
    /** The new rubric produced more invalid judge outputs; any drop in errors may just be missing data. */
    INCONCLUSIVE_MORE_INVALID_OUTPUTS,
    /** Overall false passes went down by at least one example's worth. Trade-offs are listed separately, never netted. */
    IMPROVED_FALSE_PASSES,
    /** Overall false passes moved by less than one example: noise at this held-out size. */
    WITHIN_NOISE,
    /** Overall false passes did not change. */
    NO_CHANGE_IN_FALSE_PASSES,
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
) {
    fun render(): String =
        "$name: ${before.render()} -> ${after.render()}  delta=${"%+d".format(exampleDelta)} example(s)${if (noise) "  [NOISE: below one example]" else ""}"
}

/** The before/after deltas of one criterion both rubrics judge. */
data class CriterionDelta(
    val criterionId: String,
    val falsePasses: MetricDelta,
    val falseFails: MetricDelta,
    val agreement: MetricDelta,
    val applicabilityMismatchesBefore: Int,
    val applicabilityMismatchesAfter: Int,
)

/** The before/after result, overall and per criterion. Carries both reports; no question content. */
data class RubricComparison(
    val heldOutSize: Int,
    val before: CriterionAgreementReport,
    val after: CriterionAgreementReport,
    val overallFalsePasses: MetricDelta,
    val overallFalseFails: MetricDelta,
    val overallAgreement: MetricDelta,
    val criteria: List<CriterionDelta>,
    val verdict: RubricComparisonVerdict,
    /** Worsened metrics, listed even when overall false passes improved, never netted against them. */
    val tradeoffs: List<String>,
) {
    val humanCalibrated: Boolean get() = before.humanCalibrated && after.humanCalibrated

    /** An improvement may be claimed only for a real, non-noise drop in overall false passes on owner-reviewed labels. */
    val improvementClaimable: Boolean get() = verdict == RubricComparisonVerdict.IMPROVED_FALSE_PASSES && humanCalibrated

    fun criterion(id: String): CriterionDelta? = criteria.firstOrNull { it.criterionId == id }

    fun render(): String = buildString {
        appendLine(if (!before.humanCalibrated) before.statusLine() else after.statusLine())
        if (!humanCalibrated) appendLine("Nothing below is evidence of a better rubric.")
        appendLine()
        appendLine("# Rubric comparison on the held-out set (one read, both rubrics, per criterion)")
        appendLine("before=${before.rubricVersion} after=${after.rubricVersion} heldOut n=$heldOutSize")
        appendLine("Resolution: one example = ${"%.1f".format(100.0 / heldOutSize)}% of the held-out set. Differences below one example are noise.")
        appendLine(CriterionAgreementReport.DEFINITIONS)
        appendLine()
        appendLine("## Overall (derived label versus judge overall)")
        listOf(overallFalsePasses, overallFalseFails, overallAgreement).forEach { appendLine(it.render()) }
        appendLine("invalid judge outputs: ${before.invalid} -> ${after.invalid} (never counted as agreement)")
        appendLine()
        appendLine("## Per criterion")
        criteria.forEach { c ->
            appendLine(c.criterionId)
            listOf(c.falsePasses, c.falseFails, c.agreement).forEach { appendLine("  ${it.render()}") }
            appendLine("  applicability mismatches: ${c.applicabilityMismatchesBefore} -> ${c.applicabilityMismatchesAfter}")
        }
        appendLine()
        appendLine("Verdict: $verdict")
        when (verdict) {
            RubricComparisonVerdict.REGRESSION_IN_FALSE_PASSES ->
                appendLine("Improvement NOT claimed: the new rubric passes more outcomes the labels do not. Other gains do not offset this.")
            RubricComparisonVerdict.INCONCLUSIVE_MORE_INVALID_OUTPUTS ->
                appendLine("Improvement NOT claimed: the new rubric yields more invalid outputs, so its error counts are not comparable.")
            RubricComparisonVerdict.IMPROVED_FALSE_PASSES ->
                appendLine(
                    if (improvementClaimable) "Fewer overall false passes on owner-reviewed labels."
                    else "Fewer overall false passes, but improvement NOT claimed: not every label is owner-reviewed.",
                )
            RubricComparisonVerdict.WITHIN_NOISE -> appendLine("Improvement NOT claimed: the change is smaller than one example.")
            RubricComparisonVerdict.NO_CHANGE_IN_FALSE_PASSES -> appendLine("No change in overall false passes.")
        }
        if (tradeoffs.isEmpty()) appendLine("Trade-offs: none observed.") else {
            appendLine("Trade-offs (not netted against false passes):")
            tradeoffs.forEach { appendLine("- $it") }
        }
        appendLine()
        appendLine("Disagreements before: ${before.disagreements.map { "${it.exampleId}/${it.scope}:${it.kind}" }}")
        appendLine("Disagreements after:  ${after.disagreements.map { "${it.exampleId}/${it.scope}:${it.kind}" }}")
    }
}

/** Pure comparison of two per-criterion reports measured over the same examples. No model, no I/O. */
object RubricComparator {
    fun compare(heldOutSize: Int, before: CriterionAgreementReport, after: CriterionAgreementReport): RubricComparison {
        require(heldOutSize > 0) { "heldOutSize must be positive" }
        require(before.total == after.total) { "Both reports must cover the same examples" }
        val fp = delta("overall false passes", before.overall.falsePasses, after.overall.falsePasses, heldOutSize)
        val ff = delta("overall false fails", before.overall.falseFails, after.overall.falseFails, heldOutSize)
        val ag = delta("overall agreement", before.overall.agreement, after.overall.agreement, heldOutSize)
        val common = after.criterionIds.filter { it in before.criterionIds }
        val criteria = common.map { id ->
            val b = checkNotNull(before.criterion(id))
            val a = checkNotNull(after.criterion(id))
            CriterionDelta(
                criterionId = id,
                falsePasses = delta("false passes", b.falsePasses, a.falsePasses, heldOutSize),
                falseFails = delta("false fails", b.falseFails, a.falseFails, heldOutSize),
                agreement = delta("agreement", b.agreement, a.agreement, heldOutSize),
                applicabilityMismatchesBefore = b.applicabilityMismatches,
                applicabilityMismatchesAfter = a.applicabilityMismatches,
            )
        }
        val verdict = when {
            fp.exampleDelta > 0 -> RubricComparisonVerdict.REGRESSION_IN_FALSE_PASSES
            after.invalid > before.invalid -> RubricComparisonVerdict.INCONCLUSIVE_MORE_INVALID_OUTPUTS
            fp.exampleDelta < 0 && fp.noise -> RubricComparisonVerdict.WITHIN_NOISE
            fp.exampleDelta < 0 -> RubricComparisonVerdict.IMPROVED_FALSE_PASSES
            else -> RubricComparisonVerdict.NO_CHANGE_IN_FALSE_PASSES
        }
        val tradeoffs = buildList {
            if (ff.exampleDelta > 0) add("overall false fails rose by ${ff.exampleDelta} example(s)${if (ff.noise) " (noise)" else ""}")
            if (ag.exampleDelta < 0) add("overall agreement fell by ${-ag.exampleDelta} example(s)${if (ag.noise) " (noise)" else ""}")
            if (after.invalid > before.invalid) add("invalid judge outputs rose from ${before.invalid} to ${after.invalid}")
            criteria.filter { it.falsePasses.exampleDelta > 0 }.forEach {
                add("${it.criterionId}: false passes rose by ${it.falsePasses.exampleDelta} example(s)${if (it.falsePasses.noise) " (noise)" else ""}")
            }
            (before.criterionIds - common.toSet()).forEach { add("$it is judged only by ${before.rubricVersion}: not compared") }
            (after.criterionIds - common.toSet()).forEach { add("$it is judged only by ${after.rubricVersion}: not compared") }
        }
        return RubricComparison(heldOutSize, before, after, fp, ff, ag, criteria, verdict, tradeoffs)
    }

    internal fun delta(name: String, before: Rate, after: Rate, size: Int): MetricDelta {
        val b = before.value
        val a = after.value
        val noise = b == null || a == null || abs(a - b) < 1.0 / size
        return MetricDelta(name, before, after, after.numerator - before.numerator, noise)
    }
}

/**
 * Measures two rubric versions over ONE read of the held-out set. [HeldOutSet.measureOnce] is called exactly once
 * and both rubrics judge the same examples inside it, so comparing rubrics never costs a second look at held-out
 * data. A second [compareOnHeldOutOnce] on the same set throws. Exactly once ACROSS runs is a procedure: record the
 * comparison run (run id, rubric hashes, judge cost) and never repeat it on the same split.
 */
class RubricComparisonRunner(
    private val judge: JudgePort,
    private val ledger: CostLedger,
) {
    fun compareOnHeldOutOnce(
        heldOut: HeldOutSet<CriterionCalibrationExample>,
        before: JudgeRubric,
        after: JudgeRubric,
    ): RubricComparison {
        require(before.version != after.version) { "Compare two different rubric versions, got ${before.version} twice" }
        return heldOut.measureOnce { examples ->
            runBlocking {
                val b = AgreementRunner(judge, before, ledger).measure("Held-out, before: ${before.version}", AgreementRunner.HELD_OUT, examples)
                val a = AgreementRunner(judge, after, ledger).measure("Held-out, after: ${after.version}", AgreementRunner.HELD_OUT, examples)
                RubricComparator.compare(examples.size, b, a)
            }
        }
    }
}
