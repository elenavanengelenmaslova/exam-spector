package nl.vintik.examspector.eval.calibration

import nl.vintik.examspector.eval.cost.CostSummary
import nl.vintik.examspector.eval.cost.Figure
import nl.vintik.examspector.eval.cost.TokenUsage
import nl.vintik.examspector.eval.judge.JudgeCriterionLabel
import nl.vintik.examspector.eval.judge.JudgeFailureReason
import nl.vintik.examspector.eval.judge.JudgeLabel
import nl.vintik.examspector.eval.judge.JudgeVerdict
import nl.vintik.examspector.eval.prompt.PromptEvalSupport

/** What the judge produced for one example: per-criterion labels plus its overall label, or an invalid output. */
sealed interface CriterionJudgement {
    data class Judged(val criteria: Map<String, JudgeCriterionLabel>, val overall: JudgeLabel) : CriterionJudgement
    data class Invalid(val reason: JudgeFailureReason) : CriterionJudgement
}

/**
 * One labelled example paired with what the judge said. Ids and labels only: no question content. The labelled
 * overall label is DERIVED from [human] by the rubric aggregation ([humanOverall]); it is never supplied separately.
 */
data class CriterionAgreementCase(
    val exampleId: String,
    val human: Map<String, JudgeCriterionLabel>,
    val judgement: CriterionJudgement,
    val ownerReviewed: Boolean,
    val changedByReviewer: Boolean = false,
) {
    init {
        require(human.isNotEmpty()) { "Case $exampleId has no criterion labels" }
    }

    val humanOverall: JudgeLabel get() = JudgeVerdict.aggregateLabels(human.values)
}

/** A confusion matrix over one label type: rows are the label, columns the judge. */
data class LabelConfusion<L>(val counts: Map<Pair<L, L>, Int>) {
    operator fun get(label: L, judge: L): Int = counts[label to judge] ?: 0
}

enum class CriterionDisagreementKind {
    /** Judge PASS where the label is FAIL or BORDERLINE: the judge waves through what the label does not. Most important. */
    FALSE_PASS,

    /** Judge FAIL where the label is PASS or BORDERLINE. */
    FALSE_FAIL,

    /** Exactly one side is NOT_APPLICABLE. Always a disagreement; never counted as a false pass or a false fail. */
    APPLICABILITY_MISMATCH,

    /** Judge BORDERLINE where the label is PASS or FAIL. */
    OTHER_MISMATCH,
}

/** One disagreement, for inspection. [scope] is a criterion id or [CriterionAgreementCalculator.OVERALL]. No content. */
data class CriterionDisagreement(
    val exampleId: String,
    val scope: String,
    val label: String,
    val judge: String,
    val kind: CriterionDisagreementKind,
)

/** Agreement on one criterion, over valid judge outputs only. */
data class CriterionAgreement(
    val criterionId: String,
    val agreement: Rate,
    /** Judge PASS / labels FAIL or BORDERLINE. */
    val falsePasses: Rate,
    /** Judge FAIL / labels PASS or BORDERLINE. */
    val falseFails: Rate,
    /** The label applies, the judge said NOT_APPLICABLE. */
    val judgeNotApplicableOnApplicable: Int,
    /** The label is NOT_APPLICABLE, the judge gave an applicable label. */
    val judgeApplicableOnNotApplicable: Int,
    val confusion: LabelConfusion<JudgeCriterionLabel>,
) {
    val applicabilityMismatches: Int get() = judgeNotApplicableOnApplicable + judgeApplicableOnNotApplicable
}

/** Derived overall label against the judge's overall label, over valid judge outputs only. */
data class OverallAgreement(
    val agreement: Rate,
    val falsePasses: Rate,
    val falseFails: Rate,
    val confusion: LabelConfusion<JudgeLabel>,
)

enum class ReviewGroup { OWNER_REVIEWED, NOT_REVIEWED }

/** Agreement within one review group; criterion rates are pooled over every criterion of every valid example. */
data class ReviewGroupAgreement(
    val group: ReviewGroup,
    val examples: Int,
    val invalid: Int,
    val changedByReviewer: Int,
    val overallAgreement: Rate,
    val overallFalsePasses: Rate,
    val criterionAgreement: Rate,
    val criterionFalsePasses: Rate,
)

/**
 * The per-criterion calibration report. Content-free: ids, criterion ids, labels, counts and cost figures.
 *
 * Human calibration needs every example owner-reviewed. Until then [statusLine] says NOT HUMAN-CALIBRATED and the
 * render never calls the result calibrated.
 */
data class CriterionAgreementReport(
    val title: String,
    val rubricVersion: String,
    val judgeModelId: String?,
    val criterionIds: List<String>,
    val total: Int,
    val ownerReviewed: Int,
    val invalid: Int,
    val invalidReasons: Map<JudgeFailureReason, Int>,
    val overall: OverallAgreement,
    val criteria: List<CriterionAgreement>,
    val reviewGroups: List<ReviewGroupAgreement>,
    val disagreements: List<CriterionDisagreement>,
    /** Judge calls, tokens and cost from the cost ledger (CostRole.JUDGE). */
    val judgeUsage: CostSummary,
) {
    val unreviewed: Int get() = total - ownerReviewed

    /** True only when there is at least one example and every example is owner-reviewed. */
    val humanCalibrated: Boolean get() = total > 0 && unreviewed == 0

    fun criterion(id: String): CriterionAgreement? = criteria.firstOrNull { it.criterionId == id }

    fun group(group: ReviewGroup): ReviewGroupAgreement = reviewGroups.first { it.group == group }

    fun statusLine(): String =
        if (humanCalibrated) {
            "Labels: all $total examples owner-reviewed; agreement is against owner-reviewed labels"
        } else {
            "$NOT_HUMAN_CALIBRATED: $ownerReviewed of $total examples owner-reviewed; agreement is against assistant-drafted labels"
        }

    fun render(): String = buildString {
        appendLine(statusLine())
        if (!humanCalibrated) appendLine("These figures are not evidence of judge quality.")
        appendLine()
        appendLine("# $title")
        appendLine("rubric=$rubricVersion judgeModel=${judgeModelId ?: "unavailable"}")
        appendLine("examples=$total ownerReviewed=$ownerReviewed invalidJudgeOutputs=$invalid (counted separately, never as agreement) $invalidReasons")
        appendLine(DEFINITIONS)
        appendLine()
        appendLine("## Overall (derived label versus judge overall)")
        appendLine("agreement: ${overall.agreement.render()}")
        appendLine("FALSE PASSES (most important): ${overall.falsePasses.render()}")
        appendLine("false fails: ${overall.falseFails.render()}")
        appendMatrix(JudgeLabel.entries, overall.confusion)
        appendLine()
        appendLine("## Per criterion")
        criteria.forEach { c ->
            appendLine(
                "${c.criterionId}: agreement=${c.agreement.render()} FALSE PASSES=${c.falsePasses.render()} falseFails=${c.falseFails.render()} " +
                    "applicabilityMismatches=${c.applicabilityMismatches} (judge NOT_APPLICABLE on applicable=${c.judgeNotApplicableOnApplicable}, " +
                    "judge applicable on NOT_APPLICABLE=${c.judgeApplicableOnNotApplicable})",
            )
            appendMatrix(JudgeCriterionLabel.entries, c.confusion)
        }
        appendLine()
        appendLine("## Owner-reviewed versus not reviewed")
        reviewGroups.forEach {
            appendLine(
                "${it.group}: examples=${it.examples} invalid=${it.invalid} changedByReviewer=${it.changedByReviewer} " +
                    "overallAgreement=${it.overallAgreement.render()} overallFalsePasses=${it.overallFalsePasses.render()} " +
                    "criterionAgreement=${it.criterionAgreement.render()} criterionFalsePasses=${it.criterionFalsePasses.render()}",
            )
        }
        appendLine()
        appendLine("## Judge usage (role JUDGE)")
        appendLine("calls=${judgeUsage.calls} tokens=${tokens(judgeUsage.tokens)} cost=${PromptEvalSupport.money(judgeUsage.cost)}")
        appendLine()
        appendLine("## Disagreements (${disagreements.size})")
        disagreements.forEach { appendLine("${it.exampleId}  ${it.scope}  label=${it.label}  judge=${it.judge}  ${it.kind}") }
    }

    private fun <L> StringBuilder.appendMatrix(labels: List<L>, confusion: LabelConfusion<L>) {
        appendLine("  label\\judge  " + labels.joinToString("  "))
        labels.forEach { l -> appendLine("  $l  " + labels.joinToString("  ") { j -> confusion[l, j].toString() }) }
    }

    private fun tokens(figure: Figure<TokenUsage>): String = when (figure) {
        is Figure.Value -> "input=${figure.value.inputTokens} output=${figure.value.outputTokens} (${figure.provenance.name.lowercase()})"
        is Figure.Unavailable -> "unavailable (${figure.reason})"
    }

    companion object {
        const val NOT_HUMAN_CALIBRATED = "NOT HUMAN-CALIBRATED"
        const val DEFINITIONS =
            "Definitions: false pass = judge PASS where the label is FAIL or BORDERLINE; false fail = judge FAIL where the label is PASS or " +
                "BORDERLINE; exactly one side NOT_APPLICABLE is an applicability mismatch, counted as a disagreement. Rates use valid judge outputs only."
    }
}

/** Pure per-criterion agreement metrics. No model, no I/O. Invalid judge outputs are excluded from every rate and counted apart. */
object CriterionAgreementCalculator {
    const val OVERALL = "OVERALL"

    private val notPassCriterion = setOf(JudgeCriterionLabel.FAIL, JudgeCriterionLabel.BORDERLINE)
    private val notFailCriterion = setOf(JudgeCriterionLabel.PASS, JudgeCriterionLabel.BORDERLINE)
    private val notPassOverall = setOf(JudgeLabel.FAIL, JudgeLabel.BORDERLINE)
    private val notFailOverall = setOf(JudgeLabel.PASS, JudgeLabel.BORDERLINE)
    private val notRecorded = CostSummary(0, Figure.Unavailable("no calls recorded"), Figure.Unavailable("no calls recorded"))

    fun compute(
        title: String,
        rubricVersion: String,
        criterionIds: List<String>,
        cases: List<CriterionAgreementCase>,
        judgeModelId: String? = null,
        judgeUsage: CostSummary = notRecorded,
    ): CriterionAgreementReport {
        require(criterionIds.isNotEmpty() && criterionIds.toSet().size == criterionIds.size) { "criterionIds must be non-empty and unique" }
        cases.forEach { c ->
            require(c.human.keys == criterionIds.toSet()) { "Case ${c.exampleId} is not labelled on exactly the rubric's criteria" }
            (c.judgement as? CriterionJudgement.Judged)?.let {
                require(it.criteria.keys == criterionIds.toSet()) { "Judgement of ${c.exampleId} does not cover exactly the rubric's criteria" }
            }
        }
        val judged = cases.mapNotNull { c -> (c.judgement as? CriterionJudgement.Judged)?.let { c to it } }
        val invalid = cases.mapNotNull { (it.judgement as? CriterionJudgement.Invalid)?.reason }
        return CriterionAgreementReport(
            title = title,
            rubricVersion = rubricVersion,
            judgeModelId = judgeModelId,
            criterionIds = criterionIds,
            total = cases.size,
            ownerReviewed = cases.count { it.ownerReviewed },
            invalid = invalid.size,
            invalidReasons = invalid.groupingBy { it }.eachCount(),
            overall = overall(judged),
            criteria = criterionIds.map { id -> criterion(id, judged) },
            reviewGroups = ReviewGroup.entries.map { group ->
                val members = cases.filter { (it.ownerReviewed) == (group == ReviewGroup.OWNER_REVIEWED) }
                reviewGroup(group, members, criterionIds)
            },
            disagreements = disagreements(judged, criterionIds),
            judgeUsage = judgeUsage,
        )
    }

    private fun overall(judged: List<Pair<CriterionAgreementCase, CriterionJudgement.Judged>>): OverallAgreement {
        val pairs = judged.map { (c, j) -> c.humanOverall to j.overall }
        return OverallAgreement(
            agreement = Rate(pairs.count { (h, j) -> h == j }, pairs.size),
            falsePasses = Rate(pairs.count { (h, j) -> j == JudgeLabel.PASS && h in notPassOverall }, pairs.count { (h, _) -> h in notPassOverall }),
            falseFails = Rate(pairs.count { (h, j) -> j == JudgeLabel.FAIL && h in notFailOverall }, pairs.count { (h, _) -> h in notFailOverall }),
            confusion = LabelConfusion(pairs.groupingBy { it }.eachCount()),
        )
    }

    private fun criterion(id: String, judged: List<Pair<CriterionAgreementCase, CriterionJudgement.Judged>>): CriterionAgreement {
        val pairs = judged.map { (c, j) -> c.human.getValue(id) to j.criteria.getValue(id) }
        val na = JudgeCriterionLabel.NOT_APPLICABLE
        return CriterionAgreement(
            criterionId = id,
            agreement = Rate(pairs.count { (h, j) -> h == j }, pairs.size),
            falsePasses = falsePasses(pairs),
            falseFails = Rate(pairs.count { (h, j) -> j == JudgeCriterionLabel.FAIL && h in notFailCriterion }, pairs.count { (h, _) -> h in notFailCriterion }),
            judgeNotApplicableOnApplicable = pairs.count { (h, j) -> j == na && h != na },
            judgeApplicableOnNotApplicable = pairs.count { (h, j) -> h == na && j != na },
            confusion = LabelConfusion(pairs.groupingBy { it }.eachCount()),
        )
    }

    private fun falsePasses(pairs: List<Pair<JudgeCriterionLabel, JudgeCriterionLabel>>): Rate =
        Rate(pairs.count { (h, j) -> j == JudgeCriterionLabel.PASS && h in notPassCriterion }, pairs.count { (h, _) -> h in notPassCriterion })

    private fun reviewGroup(group: ReviewGroup, members: List<CriterionAgreementCase>, criterionIds: List<String>): ReviewGroupAgreement {
        val judged = members.mapNotNull { c -> (c.judgement as? CriterionJudgement.Judged)?.let { c to it } }
        val overall = overall(judged)
        val pooled = judged.flatMap { (c, j) -> criterionIds.map { c.human.getValue(it) to j.criteria.getValue(it) } }
        return ReviewGroupAgreement(
            group = group,
            examples = members.size,
            invalid = members.size - judged.size,
            changedByReviewer = members.count { it.changedByReviewer },
            overallAgreement = overall.agreement,
            overallFalsePasses = overall.falsePasses,
            criterionAgreement = Rate(pooled.count { (h, j) -> h == j }, pooled.size),
            criterionFalsePasses = falsePasses(pooled),
        )
    }

    private fun disagreements(
        judged: List<Pair<CriterionAgreementCase, CriterionJudgement.Judged>>,
        criterionIds: List<String>,
    ): List<CriterionDisagreement> = judged.sortedBy { it.first.exampleId }.flatMap { (c, j) ->
        buildList {
            if (c.humanOverall != j.overall) {
                add(CriterionDisagreement(c.exampleId, OVERALL, c.humanOverall.name, j.overall.name, kind(JudgeCriterionLabel.of(c.humanOverall), JudgeCriterionLabel.of(j.overall))))
            }
            criterionIds.forEach { id ->
                val h = c.human.getValue(id)
                val v = j.criteria.getValue(id)
                if (h != v) add(CriterionDisagreement(c.exampleId, id, h.name, v.name, kind(h, v)))
            }
        }
    }

    private fun kind(label: JudgeCriterionLabel, judge: JudgeCriterionLabel): CriterionDisagreementKind = when {
        (label == JudgeCriterionLabel.NOT_APPLICABLE) != (judge == JudgeCriterionLabel.NOT_APPLICABLE) -> CriterionDisagreementKind.APPLICABILITY_MISMATCH
        judge == JudgeCriterionLabel.PASS -> CriterionDisagreementKind.FALSE_PASS
        judge == JudgeCriterionLabel.FAIL -> CriterionDisagreementKind.FALSE_FAIL
        else -> CriterionDisagreementKind.OTHER_MISMATCH
    }
}
