package nl.vintik.examspector.infra.aws.evalbedrock

import aws.sdk.kotlin.services.bedrockruntime.BedrockRuntimeClient
import nl.vintik.examspector.eval.calibration.JudgePortFactory
import nl.vintik.examspector.eval.judge.JudgePort
import nl.vintik.examspector.eval.prompt.RevalidationModelPort
import nl.vintik.examspector.eval.prompt.RevalidationModelPortFactory
import nl.vintik.examspector.eval.prompt.ReviewModelPort
import nl.vintik.examspector.eval.prompt.ReviewModelPortFactory

/*
 * ServiceLoader entries for the gated remote evals (registered in META-INF/services). Credentials and region
 * come from the developer's shell (default eu-west-1); nothing is read from or written to AWS config.
 * Settings are read lazily, so merely loading a factory never validates the environment or builds a client:
 * a client exists only after `create()`, i.e. only in a remote eval that is already past its env gate.
 * The created client is not closed: the eval JVM is short-lived and owns it for its whole life.
 */

private fun settings(): EvalBedrockSettings = EvalBedrockSettings.fromEnvironment(System.getenv())

private fun gateway(region: String, purpose: String): ConverseGateway =
    LoggingConverseGateway(BedrockConverseGateway(BedrockRuntimeClient { this.region = region }), purpose)

class BedrockReviewModelPortFactory : ReviewModelPortFactory {
    override val modelLabel: String get() = settings().agentModelId

    override fun create(): ReviewModelPort {
        val s = settings()
        return ConverseReviewModelPort(gateway(s.region, "review-prompt"), s.agentModelId, s.tuning)
    }
}

class BedrockRevalidationModelPortFactory : RevalidationModelPortFactory {
    override val modelLabel: String get() = settings().agentModelId

    override fun create(): RevalidationModelPort {
        val s = settings()
        return ConverseRevalidationModelPort(gateway(s.region, "revalidation"), s.agentModelId, s.tuning)
    }
}

class BedrockJudgePortFactory : JudgePortFactory {
    override val modelLabel: String get() = settings().judgeModelId

    override fun create(): JudgePort {
        val s = settings()
        return ConverseJudgePort(gateway(s.region, "judge"), s.judgeModelId, s.agentModelId)
    }
}
