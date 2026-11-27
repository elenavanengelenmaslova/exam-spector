package nl.vintik.examspector.infra.aws.agentorchestrator

/**
 * Server-owned harness invocation parameters (Req 10.1, 10.2, 10.5).
 *
 * Read from the function's environment only. There is deliberately no constructor path, setter or
 * mapping from any request DTO: a caller cannot choose the harness, model, system prompt, tools,
 * `allowedTools`, skills, limits or `actorId`. The model, system prompt and tool allowlist live on the
 * harness resource declared in SAM; this class carries only what the invoker must pass per call, with
 * explicit limits so no service default applies.
 */
data class HarnessConfig(
    val harnessArn: String,
    val endpointName: String,
    val maxIterations: Int,
    val maxTokens: Int,
    val timeoutSeconds: Int,
    /** Eval-only, server-side, off by default (see [EvalModelOverride]); never derived from a request. */
    val modelOverride: EvalModelOverride? = null,
) {
    init {
        require(harnessArn.isNotBlank()) { "harnessArn must not be blank" }
        require(endpointName.isNotBlank()) { "endpointName must not be blank" }
        require(maxIterations > 0) { "maxIterations must be positive" }
        require(maxTokens > 0) { "maxTokens must be positive" }
        require(timeoutSeconds > 0) { "timeoutSeconds must be positive" }
    }

    companion object {
        const val HARNESS_ARN_ENV = "HARNESS_ARN"
        const val ENDPOINT_NAME_ENV = "HARNESS_ENDPOINT_NAME"
        const val MAX_ITERATIONS_ENV = "HARNESS_MAX_ITERATIONS"
        const val MAX_TOKENS_ENV = "HARNESS_MAX_TOKENS"
        const val TIMEOUT_SECONDS_ENV = "HARNESS_TIMEOUT_SECONDS"

        /** Fails fast when a variable is absent or not a positive integer; limits have no silent defaults. */
        fun fromEnvironment(env: Map<String, String> = System.getenv()): HarnessConfig =
            HarnessConfig(
                harnessArn = required(env, HARNESS_ARN_ENV),
                endpointName = required(env, ENDPOINT_NAME_ENV),
                maxIterations = requiredInt(env, MAX_ITERATIONS_ENV),
                maxTokens = requiredInt(env, MAX_TOKENS_ENV),
                timeoutSeconds = requiredInt(env, TIMEOUT_SECONDS_ENV),
                modelOverride = EvalModelOverride.fromEnvironment(env),
            )

        private fun required(env: Map<String, String>, name: String): String =
            requireNotNull(env[name]?.takeIf { it.isNotBlank() }) { "$name is not set" }

        private fun requiredInt(env: Map<String, String>, name: String): Int =
            requireNotNull(required(env, name).toIntOrNull()) { "$name must be an integer" }
    }
}
