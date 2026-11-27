package nl.vintik.examspector.eval.calibration

import kotlinx.coroutines.runBlocking
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.cost.CostRole
import nl.vintik.examspector.eval.cost.Phase
import nl.vintik.examspector.eval.cost.TokenUsage
import nl.vintik.examspector.eval.cost.UsageRecord
import nl.vintik.examspector.eval.judge.JudgeOutcome
import nl.vintik.examspector.eval.judge.JudgePort
import nl.vintik.examspector.eval.judge.JudgeReferenceChunk
import nl.vintik.examspector.eval.judge.JudgeRubric
import nl.vintik.examspector.eval.judge.JudgeSubject

/** Discovered with [java.util.ServiceLoader]; until an adapter provides one the remote calibration fails loudly. */
interface JudgePortFactory {
    val modelLabel: String
    fun create(): JudgePort
}

/**
 * Runs a judge over labelled examples and builds the [AgreementReport]. Judge usage is recorded in the ledger as
 * [CostRole.JUDGE]. Tuning examples are measured freely; the held-out set only through [HeldOutSet.measureOnce].
 */
class AgreementRunner(
    private val judge: JudgePort,
    private val rubric: JudgeRubric,
    private val ledger: CostLedger,
) {
    private val phase = Phase("judge-calibration")

    suspend fun runTuning(tuning: TuningSet): AgreementReport = run("Judge calibration: tuning set", tuning.examples)

    /** Consumes the held-out set: a second call throws. */
    fun runHeldOutOnce(heldOut: HeldOutSet): AgreementReport =
        heldOut.measureOnce { examples -> runBlocking { run("Judge calibration: held-out set (single measurement)", examples) } }

    /** Judges the given examples under this runner's rubric. Internal: the one-shot guard stays with the caller (see [RubricComparisonRunner]). */
    internal suspend fun measure(title: String, examples: List<CalibrationExample>): AgreementReport = run(title, examples)

    private suspend fun run(title: String, examples: List<CalibrationExample>): AgreementReport {
        val cases = examples.map { example ->
            val result = judge.judge(rubric, subjectOf(example))
            ledger.record(
                UsageRecord(CostRole.JUDGE, phase, result.usage?.let { TokenUsage(it.inputTokens, it.outputTokens) }),
            )
            val judgement = when (val outcome = result.outcome) {
                is JudgeOutcome.Verdict -> AgreementJudgement.Labelled(outcome.verdict.label.toCalibrationLabel())
                is JudgeOutcome.Failure -> AgreementJudgement.Invalid(outcome.reason)
            }
            AgreementCase(example.id, example.category, example.label, judgement, example.humanReviewed)
        }
        return AgreementCalculator.compute(title, cases, rubric.version, judge.modelId)
    }

    private fun subjectOf(example: CalibrationExample) = JudgeSubject(
        caseId = example.id,
        originalQuestion = example.originalSummary,
        proposal = example.agentOutput,
        retrievedChunks = example.referenceMaterial.mapIndexed { i, text -> JudgeReferenceChunk("ref-${i + 1}", text) },
    )
}
