package nl.vintik.examspector.eval.batch

import nl.vintik.examspector.eval.EvalSuite
import nl.vintik.examspector.eval.RemoteEval
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Tag
import kotlin.test.Test

/**
 * Placeholder for the real batch evaluation run. Inert twice over: excluded from `test` by the
 * `remote-eval` tag, and [Disabled] because no real [BatchEvaluationPort] adapter exists yet (see
 * the task 6.2 report: the Kotlin SDK client surface for StartBatchEvaluation is unverified).
 * Never calls AWS.
 */
@RemoteEval
@Tag(EvalSuite.AGENT)
@Disabled("No real BatchEvaluationPort adapter yet; add it under software/infra/aws/eval-bedrock first.")
class BatchRemoteEval {
    @Test
    fun `whole-suite batch evaluation against the deployed harness`() {
        // Intentionally empty until the adapter exists.
    }
}
