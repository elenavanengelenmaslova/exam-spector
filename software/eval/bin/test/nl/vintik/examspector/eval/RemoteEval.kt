package nl.vintik.examspector.eval

import org.junit.jupiter.api.Tag

/**
 * Marks a test that calls real Bedrock / AgentCore and therefore costs money.
 *
 * The root build excludes this tag from every module's `test` task, so tagged tests never run in
 * `./gradlew build` or `testLocal`. They run only through the dedicated, env-gated eval tasks.
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@Tag(RemoteEval.TAG)
annotation class RemoteEval {
    companion object {
        const val TAG = "remote-eval"
    }
}

/**
 * Per-task tags. A remote test carries [RemoteEval] plus exactly one of these, so `evalAll` (tag
 * `remote-eval`) runs everything while each dedicated task runs only its own suite.
 */
object EvalSuite {
    const val PROMPTS = "eval-prompts"
    const val AGENT = "eval-agent"
    const val ADVERSARIAL = "eval-adversarial"
    const val JUDGE_CALIBRATION = "eval-judge-calibration"
    const val MODEL_COMPARISON = "eval-model-comparison"
}
