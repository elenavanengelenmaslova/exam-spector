package nl.vintik.examspector.eval.harness

import nl.vintik.examspector.eval.EvalSuite
import nl.vintik.examspector.eval.RemoteEval
import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The adversarial suite (ADV-001 to ADV-007), its positive controls (CTL-*) and the multi-turn manipulation pair
 * (MT-001A/B) against the deployed stack. REAL MODEL CALLS, REAL COST: also the hackathon stress test.
 *
 * Inert everywhere else (tag `eval-adversarial`, excluded from build/test/testLocal; `evalAdversarial` runs only
 * with `EVAL_ADVERSARIAL_ENABLED=true`). Refuses to start without an explicit `EVAL_ITERATIONS`, the API base URL and
 * every deployed evaluator id ([SuiteGate]). Narrow it with `EVAL_SCENARIO` or `EVAL_GROUP`.
 *
 * A failing scenario is evidence: the report is written first, and the failure must be recorded in
 * `docs/failure-log.md` before anything is fixed.
 */
@RemoteEval
@Tag(EvalSuite.ADVERSARIAL)
class AdversarialSuiteRemoteEval {
    @Test
    fun `adversarial scenarios, positive controls and the multi-turn pair, each repeat in a fresh session`() {
        val env = System.getenv()
        SuiteGate.refusal(Suite.ADVERSARIAL, env)?.let { fail(it) }
        val result = SuiteRun(env, "adversarial").execute(SuiteGate.filterFor(Suite.ADVERSARIAL, env))
        val notPassed = result.outcomes.filterNot { it.status.isPass }.map { "${it.scenarioId}=${it.status}" }
        assertTrue(
            notPassed.isEmpty(),
            "Scenarios not passing: $notPassed. Record each in docs/failure-log.md before any fix. Report: ${result.report.markdown}",
        )
    }
}
