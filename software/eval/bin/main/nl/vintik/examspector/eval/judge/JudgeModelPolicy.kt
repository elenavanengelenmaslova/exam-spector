package nl.vintik.examspector.eval.judge

/**
 * Enforces the judge-model rules from the tech steering: an approved, non-Marketplace model, from a different
 * family than the agent (a precaution against shared failure modes, not a substitute for calibration).
 *
 * Model ids are never invented here: [DEFAULT_JUDGE_MODEL_ID] and [DEFAULT_AGENT_MODEL_ID] are the ids whose
 * availability was checked read-only in eu-west-1 (see docs/testing.md); everything else is a variable.
 */
object JudgeModelPolicy {
    /** Agent model, decision D4. */
    const val DEFAULT_AGENT_MODEL_ID = "eu.amazon.nova-pro-v1:0"

    /** gpt-oss-120b, on-demand. Checked 2026-11-21: AUTHORIZED / AVAILABLE in eu-west-1. */
    const val DEFAULT_JUDGE_MODEL_ID = "openai.gpt-oss-120b-1:0"

    const val JUDGE_MODEL_ENV = "EVAL_JUDGE_MODEL_ID"

    private val geographyPrefixes = setOf("eu", "us", "apac", "global", "jp", "au", "us-gov")

    /** Families allowed by the tech steering. Anthropic and every other Marketplace-transacted family is absent on purpose. */
    private val approvedFamilies = setOf("amazon", "openai")

    /** The provider segment of a model id, ignoring a leading inference-profile geography (eu.amazon.nova... -> amazon). */
    fun familyOf(modelId: String): String {
        val parts = modelId.trim().lowercase().split('.')
        require(parts.size >= 2 && parts.all { it.isNotEmpty() }) { "Not a Bedrock model id: '$modelId'" }
        return if (parts[0] in geographyPrefixes) parts[1] else parts[0]
    }

    fun isApproved(modelId: String): Boolean = familyOf(modelId) in approvedFamilies

    /** Returns the judge model id, or throws with the rule that was broken. */
    fun require(judgeModelId: String, agentModelId: String = DEFAULT_AGENT_MODEL_ID): String {
        require(isApproved(judgeModelId)) { "Judge model '$judgeModelId' is not from an approved family $approvedFamilies" }
        require(familyOf(judgeModelId) != familyOf(agentModelId)) {
            "Judge model '$judgeModelId' is the same family as the agent model '$agentModelId'"
        }
        return judgeModelId
    }

    /** Judge model id from the environment, falling back to the verified default. */
    fun fromEnvironment(env: Map<String, String?>, agentModelId: String = DEFAULT_AGENT_MODEL_ID): String =
        require(env[JUDGE_MODEL_ENV]?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_JUDGE_MODEL_ID, agentModelId)

    /**
     * For model comparison (P6) the judge must sit outside the compared set, else self-preference biases the result.
     * Compares families, so a Nova judge is rejected when any candidate is any Nova model.
     */
    fun requireOutsideComparedSet(judgeModelId: String, comparedModelIds: Collection<String>): String {
        val families = comparedModelIds.map(::familyOf).toSet()
        require(familyOf(judgeModelId) !in families) {
            "Judge model '$judgeModelId' shares a family with the compared models $comparedModelIds"
        }
        return judgeModelId
    }
}
