package nl.vintik.examspector.eval.calibration

import kotlinx.coroutines.runBlocking
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.cost.CostRole
import nl.vintik.examspector.eval.cost.Phase
import nl.vintik.examspector.eval.cost.TokenUsage
import nl.vintik.examspector.eval.cost.UsageRecord
import nl.vintik.examspector.eval.judge.JudgeOutcome
import nl.vintik.examspector.eval.judge.JudgePort
import nl.vintik.examspector.eval.judge.JudgeRubric
import nl.vintik.examspector.eval.judge.JudgeVerdictValidator

/** Discovered with [java.util.ServiceLoader]; until an adapter provides one the remote calibration fails loudly. */
interface JudgePortFactory {
    val modelLabel: String
    fun create(): JudgePort
}

/**
 * Runs a judge over the schema-2 examples and builds the per-criterion [CriterionAgreementReport]. Only schema-2
 * examples are accepted: the legacy schema-1 set is retired from measurement (owner decision, 2026-11-28).
 *
 * Every judge call is recorded in the ledger as [CostRole.JUDGE] under a phase naming the rubric and the set, and the
 * report carries that phase's usage. Every verdict is re-checked with [JudgeVerdictValidator] against this runner's
 * rubric, so a verdict without a result per criterion, or with NOT_APPLICABLE where the rubric forbids it, is an
 * invalid output and never agreement. Tuning examples are measured freely; the held-out set only through
 * [HeldOutSet.measureOnce].
 */
class AgreementRunner(
    private val judge: JudgePort,
    private val rubric: JudgeRubric,
    private val ledger: CostLedger,
    /** Receives every judged case (ids and labels only), so a run's verdicts can be kept and re-scored later. */
    private val onCase: (CriterionAgreementCase) -> Unit = {},
) {
    suspend fun runTuning(tuning: TuningSet<CriterionCalibrationExample>): CriterionAgreementReport =
        run("Judge calibration per criterion: tuning set", TUNING, tuning.examples)

    /** Consumes the held-out set: a second call throws. */
    fun runHeldOutOnce(heldOut: HeldOutSet<CriterionCalibrationExample>): CriterionAgreementReport =
        heldOut.measureOnce { examples ->
            runBlocking { run("Judge calibration per criterion: held-out set (single measurement)", HELD_OUT, examples) }
        }

    /** Judges the given examples under this runner's rubric. Internal: the one-shot guard stays with the caller (see [RubricComparisonRunner]). */
    internal suspend fun measure(title: String, setName: String, examples: List<CriterionCalibrationExample>): CriterionAgreementReport =
        run(title, setName, examples)

    private suspend fun run(title: String, setName: String, examples: List<CriterionCalibrationExample>): CriterionAgreementReport {
        val criterionIds = rubric.criteria.map { it.id }
        val phase = Phase("judge-calibration:${rubric.version}:$setName")
        val cases = examples.map { example ->
            require(example.criterionLabels.keys == criterionIds.toSet()) {
                "Example ${example.id} is not labelled on exactly the criteria of ${rubric.version}"
            }
            val result = judge.judge(rubric, example.judgeSubject())
            ledger.record(UsageRecord(CostRole.JUDGE, phase, result.usage?.let { TokenUsage(it.inputTokens, it.outputTokens) }))
            CriterionAgreementCase(
                exampleId = example.id,
                human = example.labels,
                judgement = judgementOf(result.outcome),
                ownerReviewed = example.ownerReviewed,
                changedByReviewer = example.provenance.changedByReviewer,
            ).also(onCase)
        }
        return CriterionAgreementCalculator.compute(
            title, rubric.version, criterionIds, cases, judge.modelId, ledger.summary(CostRole.JUDGE, phase),
        )
    }

    private fun judgementOf(outcome: JudgeOutcome): CriterionJudgement = when (outcome) {
        is JudgeOutcome.Failure -> CriterionJudgement.Invalid(outcome.reason)
        is JudgeOutcome.Verdict -> when (val checked = JudgeVerdictValidator.validate(rubric, outcome.verdict)) {
            is JudgeOutcome.Failure -> CriterionJudgement.Invalid(checked.reason)
            is JudgeOutcome.Verdict ->
                CriterionJudgement.Judged(checked.verdict.criteria.associate { it.criterionId to it.label }, checked.verdict.label)
        }
    }

    internal companion object {
        const val TUNING = "tuning"
        const val HELD_OUT = "held-out"
    }
}
