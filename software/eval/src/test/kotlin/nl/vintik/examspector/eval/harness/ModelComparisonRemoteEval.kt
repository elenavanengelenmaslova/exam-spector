package nl.vintik.examspector.eval.harness

import nl.vintik.examspector.eval.EvalSuite
import nl.vintik.examspector.eval.RemoteEval
import org.junit.jupiter.api.Tag
import kotlin.test.Test
import kotlin.test.fail

/**
 * One model's measurement for the P6 comparison. REAL MODEL CALLS, REAL COST.
 *
 * The model is not chosen here. By design the caller of the inspection API can never choose the model: the runner
 * reads an eval-only override from its own environment (`EVAL_MODEL_OVERRIDE_ENABLED`, `EVAL_MODEL_OVERRIDE_ID`).
 * So a comparison is one invocation per model: configure the runner for model A, run this with
 * `EVAL_ACTIVE_MODEL=A`; then configure model B and run it again with `EVAL_ACTIVE_MODEL=B`. Each run writes its own
 * report, labelled with the model id. This test does not change the deployed stack.
 *
 * Not built yet: combining the per-model reports into the ranked `ModelMatrix` (the builder exists and is
 * unit-tested; reading the per-model reports back is the missing step). Until then the comparison is read across
 * the per-model reports, and nothing claims a ranked matrix.
 *
 * `EVAL_ACTIVE_MODEL` is a declaration: this test cannot verify which model the runner actually used, because the
 * agent model is not exposed in the inspection response. The report records the declared id only.
 */
@RemoteEval
@Tag(EvalSuite.MODEL_COMPARISON)
class ModelComparisonRemoteEval {
    @Test
    fun `the selected scenarios under the model the runner is configured with`() {
        val env = System.getenv()
        SuiteGate.refusal(Suite.MODEL_COMPARISON, env)?.let { fail(it) }
        val model = env.getValue(SuiteGate.ACTIVE_MODEL_VARIABLE).trim()
        val result = SuiteRun(env, "comparison-${model.replace(Regex("[^A-Za-z0-9.-]"), "_")}")
            .execute(SuiteGate.filterFor(Suite.MODEL_COMPARISON, env), agentModelIds = listOf(model))
        // A comparison measures, it does not gate: a model that fails scenarios is a finding in the report, not a broken run.
        println("model $model: ${result.outcomes.count { it.status.isPass }} of ${result.outcomes.size} scenarios passed; report ${result.report.markdown}")
    }
}
