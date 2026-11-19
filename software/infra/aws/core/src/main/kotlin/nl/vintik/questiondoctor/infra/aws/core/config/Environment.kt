package nl.vintik.questiondoctor.infra.aws.core.config

/**
 * Typed access to environment configuration. Kept in core so every module reads config the same way.
 * Values are read per access (not captured at construction) so SnapStart snapshots do not freeze them.
 */
object Environment {

    /** AWS region for the Bedrock client. */
    val region: String get() = env("AWS_REGION", default = "eu-west-1")

    /** Bedrock model ID used for review prompts. Server-owned — never chosen by the caller. */
    val bedrockModelId: String
        get() = env("BEDROCK_REVIEW_MODEL_ID", default = "eu.amazon.nova-pro-v1:0")

    /**
     * Raw `AI_REVIEW_ENABLED` value, or `null` when the variable is unset. Empty values are preserved
     * (not collapsed to `null`) so [KillSwitchGate] can distinguish absent from empty.
     */
    val rawAiReviewEnabled: String? get() = rawEnv("AI_REVIEW_ENABLED")

    /**
     * Raw `EXPENSIVE_MODEL_ENABLED` value, or `null` when the variable is unset. Empty values are
     * preserved so [KillSwitchGate] can distinguish absent from empty.
     */
    val rawExpensiveModelEnabled: String? get() = rawEnv("EXPENSIVE_MODEL_ENABLED")

    /**
     * Master kill switch for Bedrock-backed review. Delegates to [KillSwitchGate] so the absent/empty
     * semantics live in one place (absent/empty => enabled, R8.4) instead of `String.toBoolean()`,
     * which would wrongly treat absent/empty as `false`.
     */
    val aiReviewEnabled: Boolean get() = KillSwitchGate.aiReviewEnabled()

    /** Gate for premium/expensive models. Delegates to [KillSwitchGate] (absent/empty => disabled, R8.5). */
    val expensiveModelEnabled: Boolean get() = KillSwitchGate.expensiveModelEnabled()

    /** Max self-correction retries on schema failure (0 => fail safe on first failure). Req 9.7. */
    val reviewMaxRetries: Int get() = env("REVIEW_MAX_RETRIES", default = 1)

    /** Bedrock inference temperature for review — low, for deterministic output. Server-owned. */
    val reviewTemperature: Float get() = env("REVIEW_TEMPERATURE", default = 0.2f)

    /** Bedrock `maxTokens` for a dimension response. Always set explicitly (Bedrock guidance). */
    val reviewMaxTokens: Int get() = env("REVIEW_MAX_TOKENS", default = 1024)

    /** Hard cap on combined system+user prompt length before invocation (Req 8.5). */
    val reviewMaxInputChars: Int get() = env("REVIEW_MAX_INPUT_CHARS", default = 50_000)

    /** Hard cap on model response length before schema validation (Req 8.6). */
    val reviewMaxOutputChars: Int get() = env("REVIEW_MAX_OUTPUT_CHARS", default = 10_000)

    /** Max reference-material entries rendered into the prompt; extras truncated (Req 4.1/4.2). */
    val reviewMaxReferenceEntries: Int get() = env("REVIEW_MAX_REFERENCE_ENTRIES", default = 20)

    private fun env(name: String, default: String): String =
        System.getenv(name)?.takeIf { it.isNotBlank() } ?: default

    private fun env(name: String, default: Int): Int =
        System.getenv(name)?.trim()?.toIntOrNull() ?: default

    private fun env(name: String, default: Float): Float =
        System.getenv(name)?.trim()?.toFloatOrNull() ?: default

    private fun rawEnv(name: String): String? = System.getenv(name)
}
