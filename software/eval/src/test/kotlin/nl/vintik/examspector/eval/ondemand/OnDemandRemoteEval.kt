package nl.vintik.examspector.eval.ondemand

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import nl.vintik.examspector.eval.EvalSuite
import nl.vintik.examspector.eval.RemoteEval
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.harness.EvaluationLevel
import nl.vintik.examspector.eval.harness.EvaluationRequest
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File
import java.util.ServiceLoader
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Smoke test of the real on-demand `Evaluate` path (task 6.1). REAL MODEL CALL, REAL COST.
 *
 * Inert in build/test/testLocal (remote-eval tag is excluded). Runs only via
 * `EVAL_AGENT_ENABLED=true ./gradlew :software:eval:evalAgent` after the user approves the cost, with
 * EVAL_ONDEMAND_SPANS_FILE pointing at a JSON array of one session's spans. Needs an
 * [OnDemandEvaluateGatewayFactory] on the test runtime classpath (ServiceLoader), provided by
 * software/infra/aws/eval-aws; without one it fails explicitly instead of passing vacuously.
 */
@RemoteEval
@Tag(EvalSuite.AGENT)
class OnDemandRemoteEval {
    @Test
    fun `a real session is evaluated with a built-in session level evaluator`() {
        val factory = ServiceLoader.load(OnDemandEvaluateGatewayFactory::class.java).firstOrNull()
            ?: fail("No OnDemandEvaluateGatewayFactory on the classpath: add the eval-aws module to the eval test runtime. Nothing was called.")
        val path = System.getenv("EVAL_ONDEMAND_SPANS_FILE")
            ?: fail("EVAL_ONDEMAND_SPANS_FILE is not set. Nothing was called.")
        val spans = Json.parseToJsonElement(File(path).readText()).jsonArray
        val ledger = CostLedger(null)
        val results = runBlocking {
            OnDemandEvaluation(factory.create(), ledger)
                .evaluate(EvaluationRequest("Builtin.GoalSuccessRate", EvaluationLevel.SESSION, spans))
        }
        println(results)
        println(ledger.report())
        assertTrue(results.isNotEmpty() && results.none { it.isError }, "on-demand evaluation returned no result or an error result; record it in docs/failure-log.md")
    }
}
