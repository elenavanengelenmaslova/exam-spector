package nl.vintik.examspector.eval.calibration

import kotlinx.coroutines.runBlocking
import nl.vintik.examspector.eval.EvalSuite
import nl.vintik.examspector.eval.RemoteEval
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.judge.JudgeModelPolicy
import nl.vintik.examspector.eval.judge.JudgeRubricLoader
import nl.vintik.examspector.eval.prompt.PromptEvalSupport
import nl.vintik.examspector.eval.report.RedactionCheck
import nl.vintik.examspector.eval.report.RedactionFingerprints
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File
import java.util.ServiceLoader
import kotlin.test.fail

/**
 * Per-criterion judge calibration on the schema-2 set (task 18.7). REAL MODEL CALLS, REAL COST.
 *
 * Inert in build/test/testLocal (remote-eval tag excluded). Runs via `evalJudgeCalibration` after the owner approves
 * the cost, and refuses to start unless every setting is explicit ([CalibrationRunGate]):
 *
 * - tuning set: `EVAL_JUDGE_CALIBRATION_ENABLED=true EVAL_CALIBRATION_SET=v2 EVAL_RUBRIC=judge-rubric-v3 EVAL_HELD_OUT_COMPARE=false`
 * - the one held-out comparison: `... EVAL_RUBRIC=judge-rubric-v3 EVAL_RUBRIC_BASELINE=judge-rubric-v2 EVAL_HELD_OUT_COMPARE=true`
 *
 * The schema-1 set is retired from measurement. The judge comes from a [JudgePortFactory] on the classpath
 * (ServiceLoader, `software:infra:aws:eval-bedrock`). The report is written under `build/reports/eval/` after the
 * redaction check, with the judge cost from the ledger (CostRole.JUDGE).
 */
@RemoteEval
@Tag(EvalSuite.JUDGE_CALIBRATION)
class JudgeCalibrationRemoteEval {
    @Test
    fun `per-criterion judge agreement on the v2 set, or the one held-out rubric comparison`() {
        val env = System.getenv()
        CalibrationRunGate.refusal(env)?.let { fail(it) }
        val plan = checkNotNull(CalibrationRunGate.plan(env))
        val rubric = JudgeRubricLoader.load(plan.rubricId).rubric
        val baseline = plan.baselineRubricId?.let { JudgeRubricLoader.load(it).rubric }
        val set = CriterionCalibrationLoader.loadDefault()
        val splitResult = CriterionSplitLoader.loadDefault(set)
        CalibrationRunGate.readinessProblems(plan, set, splitResult, listOfNotNull(rubric, baseline)).takeIf { it.isNotEmpty() }?.let {
            fail("Judge calibration not started: ${it.joinToString("; ")}. Nothing was called and nothing was spent.")
        }
        val split = checkNotNull(splitResult.split)
        val factory = ServiceLoader.load(JudgePortFactory::class.java).firstOrNull()
            ?: fail("No JudgePortFactory on the classpath: the remote judge adapter is missing. Nothing was called.")
        val judge = factory.create()
        JudgeModelPolicy.require(judge.modelId)
        val ledger = CostLedger(PromptEvalSupport.priceRates(env))

        val (name, body) = if (plan.heldOutCompare) {
            "judge-rubric-comparison.md" to
                RubricComparisonRunner(judge, ledger).compareOnHeldOutOnce(split.heldOut, checkNotNull(baseline), rubric).render()
        } else {
            "judge-calibration.md" to runBlocking { AgreementRunner(judge, rubric, ledger).runTuning(split.tuning) }.render()
        }
        val cost = ledger.report().judge
        val text = body + "\nJudge cost (all calls of this run): ${PromptEvalSupport.money(cost.cost)} over ${cost.calls} calls\n"
        val redaction = RedactionCheck(
            listOfNotNull(rubric, baseline).fold(RedactionFingerprints().withCriterionCalibration(set.examples)) { f, r -> f.withRubric(r) },
        )
        val checked = redaction.assertRedacted(text) // printed and written only after the redaction check
        println(checked)
        File("build/reports/eval").apply { mkdirs() }.resolve(name).writeText(checked)
    }
}
