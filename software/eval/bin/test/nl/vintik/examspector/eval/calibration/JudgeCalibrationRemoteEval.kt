package nl.vintik.examspector.eval.calibration

import nl.vintik.examspector.eval.report.ReportRedaction
import kotlinx.coroutines.runBlocking
import nl.vintik.examspector.eval.EvalSuite
import nl.vintik.examspector.eval.RemoteEval
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.judge.JudgeModelPolicy
import nl.vintik.examspector.eval.judge.JudgeRubricLoader
import nl.vintik.examspector.eval.prompt.PromptEvalSupport
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File
import java.util.ServiceLoader
import kotlin.test.assertNotNull
import kotlin.test.fail

/**
 * Judge calibration over the TUNING set only (task 8.4). REAL MODEL CALLS, REAL COST.
 *
 * Inert in build/test/testLocal (remote-eval tag excluded). Runs via `evalJudgeCalibration` after the user approves
 * the cost. Needs a [JudgePortFactory] on the classpath (ServiceLoader); none exists yet, so it fails with an
 * explicit message instead of passing vacuously. The held-out set is not touched here (task 8.5).
 */
@RemoteEval
@Tag(EvalSuite.JUDGE_CALIBRATION)
class JudgeCalibrationRemoteEval {
    @Test
    fun `judge agreement with human labels on the tuning set`() {
        val factory = ServiceLoader.load(JudgePortFactory::class.java).firstOrNull()
            ?: fail("No JudgePortFactory on the classpath: the remote judge adapter (under software/infra/aws) is not built yet. Nothing was called.")
        val split = assertNotNull(SplitLoader.loadDefault().split, "calibration split does not load")
        val judge = factory.create()
        JudgeModelPolicy.require(judge.modelId)
        val ledger = CostLedger(PromptEvalSupport.priceRates(System.getenv()))
        val report = runBlocking { AgreementRunner(judge, JudgeRubricLoader.load("v1").rubric, ledger).runTuning(split.tuning) }
        val cost = ledger.report().judge
        val text = report.render() + "\nJudge cost: ${PromptEvalSupport.money(cost.cost)} over ${cost.calls} calls\n"
        println(text)
        File("build/reports/eval").apply { mkdirs() }.resolve("judge-calibration.md").writeText(ReportRedaction.assertRedacted(text))
    }
}
