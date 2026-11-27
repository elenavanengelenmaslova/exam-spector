package nl.vintik.examspector.eval.prompt

import nl.vintik.examspector.eval.report.ReportRedaction
import kotlinx.coroutines.runBlocking
import nl.vintik.examspector.eval.EvalSuite
import nl.vintik.examspector.eval.RemoteEval
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.selection.RepeatCount
import nl.vintik.examspector.eval.selection.ScenarioFilter
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File
import java.util.ServiceLoader
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Focused eval of the revalidation path we own (task 5.2). REAL MODEL CALLS, REAL COST.
 *
 * Inert in build/test/testLocal (remote-eval tag is excluded). Runs only via
 * `EVAL_PROMPTS_ENABLED=true ./gradlew :software:eval:evalPrompts` (or evalAll), and only after the
 * user approves the cost. It needs a [RevalidationModelPortFactory] on the classpath (ServiceLoader);
 * none exists yet, so today it fails with an explicit message instead of passing vacuously.
 *
 * Optional env: EVAL_SCENARIO (a case id, e.g. RV-005), EVAL_ITERATIONS (default 3), and token
 * prices EVAL_PRICE_INPUT_PER_MILLION / EVAL_PRICE_OUTPUT_PER_MILLION / EVAL_PRICE_CACHE_READ_PER_MILLION.
 * Without prices, cost is reported as unavailable.
 */
@RemoteEval
@Tag(EvalSuite.PROMPTS)
class RevalidationPromptRemoteEval {
    @Test
    fun `revalidation path flags bad proposals and accepts sound ones`() {
        val env = System.getenv()
        val factory = ServiceLoader.load(RevalidationModelPortFactory::class.java).firstOrNull()
            ?: fail("No RevalidationModelPortFactory on the classpath: the remote adapter (under software/infra/aws) is not built yet. Nothing was called.")
        val repeats = RepeatCount.fromEnvironment(env).getOrThrow()
        val filter = ScenarioFilter.fromEnvironment(env)
        val cases = RevalidationFixtureLoader.load().filter { filter.scenarioId == null || it.id.equals(filter.scenarioId, true) }
        assertTrue(cases.isNotEmpty(), "no revalidation case matches EVAL_SCENARIO=${filter.scenarioId}")
        val rates = PromptEvalSupport.priceRates(env)
        val report = runBlocking {
            RevalidationEvalRunner(factory.create(), CostLedger(rates), factory.modelLabel).run(cases, repeats)
        }
        val text = report.render()
        println(text)
        File("build/reports/eval").apply { mkdirs() }.resolve("revalidation-prompt-eval.md").writeText(ReportRedaction.assertRedacted(text))
        // Deterministic assertions are the gate. Failures are findings to record in docs/failure-log.md before any fix.
        val failures = report.runs.filterNot { it.passed }
        assertTrue(failures.isEmpty(), "${failures.size} revalidation run(s) failed; see build/reports/eval/revalidation-prompt-eval.md and record them in docs/failure-log.md")
    }
}
