package nl.vintik.examspector.infra.aws.agentorchestrator

/**
 * Eval-only, server-side per-invocation harness model override (pillar P6, task 9.1).
 *
 * It is read from the inspection runner's environment only. No request DTO, no event payload and no stored
 * inspection field can reach it, so the caller of `POST /v1/inspections` still never chooses the model.
 * It is OFF unless BOTH [ENABLED_ENV] is `true` and [MODEL_ID_ENV] names an approved, non-Marketplace
 * model; a half-configured or unapproved setting fails fast instead of silently falling back.
 *
 * Held constant: the override replaces the harness's whole model configuration for that call, so the
 * values the harness resource declares (API format, per-call max tokens, temperature) are restated here
 * and pinned to the SAM template by a contract test. Only the model id varies.
 */
data class EvalModelOverride(val modelId: String) {
    init {
        require(isApprovedFamily(modelId)) { "Eval model override is not from an approved model family" }
    }

    companion object {
        const val ENABLED_ENV = "EVAL_MODEL_OVERRIDE_ENABLED"
        const val MODEL_ID_ENV = "EVAL_MODEL_OVERRIDE_ID"

        /** Mirrors the harness resource in SAM (`Model.BedrockModelConfig`); pinned by a contract test. */
        const val API_FORMAT = "converse_stream"
        const val MAX_TOKENS_PER_CALL = 4096
        const val TEMPERATURE = 0.0f

        /** Same rule as the eval module's JudgeModelPolicy (amazon, openai); Anthropic and other Marketplace families are absent. */
        private val approvedFamilies = setOf("amazon", "openai")
        private val geographyPrefixes = setOf("eu", "us", "apac", "global", "jp", "au", "us-gov")

        fun isApprovedFamily(modelId: String): Boolean {
            val parts = modelId.trim().lowercase().split('.')
            if (parts.size < 2 || parts.any { it.isEmpty() }) return false
            val family = if (parts[0] in geographyPrefixes) parts[1] else parts[0]
            return family in approvedFamilies
        }

        /** `null` (default behaviour) unless explicitly enabled; throws on a partial or unapproved setting. */
        fun fromEnvironment(env: Map<String, String>): EvalModelOverride? {
            val enabled = env[ENABLED_ENV]?.trim()?.lowercase() == "true"
            val modelId = env[MODEL_ID_ENV]?.trim()?.takeIf { it.isNotEmpty() }
            if (!enabled) {
                require(modelId == null) { "$MODEL_ID_ENV is set but $ENABLED_ENV is not true" }
                return null
            }
            return EvalModelOverride(requireNotNull(modelId) { "$ENABLED_ENV is true but $MODEL_ID_ENV is not set" })
        }
    }
}
