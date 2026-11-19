package nl.vintik.questiondoctor.infra.aws.core.config

/**
 * Server-owned AI review parameters (Requirement 8.1). These are the only source of the Bedrock
 * inference settings and the input/output/reference size caps; nothing in the request payload can
 * set them — a caller supplies only the question and optional exam context.
 *
 * Built from [Environment] via [fromEnvironment], which reads each value per access (SnapStart-safe)
 * with a safe default, matching the existing `Environment.env(name, default)` pattern.
 */
data class ReviewTuning(
    /** Self-correction retries on schema failure; 0 => fail safe on the first failure (Req 9.7). */
    val maxRetries: Int,
    /** Bedrock inference temperature — low, for deterministic review. */
    val temperature: Float,
    /** Bedrock `maxTokens` per dimension response; always set explicitly (Bedrock guidance). */
    val maxTokens: Int,
    /** Max combined system+user prompt length before invocation (Req 8.5). */
    val maxInputChars: Int,
    /** Max model response length before schema validation (Req 8.6). */
    val maxOutputChars: Int,
    /** Max reference-material entries rendered into the prompt; extras truncated (Req 4.1/4.2). */
    val maxReferenceEntries: Int,
) {
    companion object {
        /** Reads every tuning value from [Environment] (per access, SnapStart-safe, with defaults). */
        fun fromEnvironment(): ReviewTuning =
            ReviewTuning(
                maxRetries = Environment.reviewMaxRetries,
                temperature = Environment.reviewTemperature,
                maxTokens = Environment.reviewMaxTokens,
                maxInputChars = Environment.reviewMaxInputChars,
                maxOutputChars = Environment.reviewMaxOutputChars,
                maxReferenceEntries = Environment.reviewMaxReferenceEntries,
            )
    }
}
