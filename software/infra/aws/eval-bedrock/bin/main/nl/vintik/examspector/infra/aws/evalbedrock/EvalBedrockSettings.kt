package nl.vintik.examspector.infra.aws.evalbedrock

import nl.vintik.examspector.eval.judge.JudgeModelPolicy
import nl.vintik.examspector.infra.aws.core.config.ReviewTuning

/**
 * Server-owned configuration of the eval adapters. Nothing here comes from a fixture or from the code under test.
 *
 * - [agentModelId]: `EVAL_PROMPT_MODEL_ID`, default Nova Pro. Only approved, non-Marketplace families.
 * - [judgeModelId]: `EVAL_JUDGE_MODEL_ID`, default gpt-oss-120b, via [JudgeModelPolicy] (approved family AND a
 *   different family from [agentModelId]).
 * - [tuning]: the production review settings (temperature, max tokens, caps, retries) so the eval measures the
 *   prompts under the settings production uses.
 *
 * Availability of a model id in the account is NOT checked here and never assumed; see docs/testing.md.
 */
internal data class EvalBedrockSettings(
    val region: String,
    val agentModelId: String,
    val judgeModelId: String,
    val tuning: ReviewTuning,
) {
    companion object {
        const val PROMPT_MODEL_ENV = "EVAL_PROMPT_MODEL_ID"
        const val DEFAULT_REGION = "eu-west-1"

        fun fromEnvironment(env: Map<String, String?>, tuning: ReviewTuning = ReviewTuning.fromEnvironment()): EvalBedrockSettings {
            val agent = env[PROMPT_MODEL_ENV]?.trim()?.takeIf { it.isNotEmpty() } ?: JudgeModelPolicy.DEFAULT_AGENT_MODEL_ID
            require(JudgeModelPolicy.isApproved(agent)) { "$PROMPT_MODEL_ENV is not from an approved family (no Marketplace models)" }
            val judge = JudgeModelPolicy.fromEnvironment(env, agent)
            val region = (env["AWS_REGION"] ?: env["AWS_DEFAULT_REGION"])?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_REGION
            return EvalBedrockSettings(region, agent, judge, tuning)
        }
    }
}
