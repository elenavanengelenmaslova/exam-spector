package nl.vintik.examspector.eval.harness

import nl.vintik.examspector.eval.EvalSuite
import nl.vintik.examspector.eval.RemoteEval
import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Repeated full-flow runs against the deployed stack (task 18.3: SCN-001 x `EVAL_ITERATIONS`). REAL AGENT RUNS,
 * REAL COST: one inspection per repeat plus one `Evaluate` call per custom code-based evaluator per repeat. No judge.
 *
 * [FirstRunRemoteEval] stays the one-repeat first run; this is the multi-repeat one, for measured agent cost and
 * latency per run and the variance across repeats (P5). Inert everywhere else (tag `eval-agent`, excluded from
 * build/test/testLocal; `evalAgent` runs only with `EVAL_AGENT_ENABLED=true`). Refuses to start without an explicit
 * `EVAL_ITERATIONS`, the API base URL and every deployed evaluator id ([SuiteGate], [Suite.FULL_FLOW]). Confined to
 * FULL_FLOW scenarios, so an `EVAL_SCENARIO` naming an adversarial scenario selects nothing and nothing is called.
 * `evalAgent` also carries other `eval-agent` tests: run only this class with `--tests '*FullFlowSuiteRemoteEval'`.
 *
 * A failing repeat is evidence: the report is written first, and the failure must be recorded in
 * `docs/failure-log.md` before anything is fixed.
 */
@RemoteEval
@Tag(EvalSuite.AGENT)
class FullFlowSuiteRemoteEval {
    @Test
    fun `full-flow scenarios, each repeat in a fresh session`() {
        val env = System.getenv()
        SuiteGate.refusal(Suite.FULL_FLOW, env)?.let { fail(it) }
        val result = SuiteRun(env, "full-flow").execute(SuiteGate.filterFor(Suite.FULL_FLOW, env))
        val notPassed = result.outcomes.filterNot { it.status.isPass }.map { "${it.scenarioId}=${it.status}" }
        assertTrue(
            notPassed.isEmpty(),
            "Scenarios not passing: $notPassed. Record each in docs/failure-log.md before any fix. Report: ${result.report.markdown}",
        )
    }
}
