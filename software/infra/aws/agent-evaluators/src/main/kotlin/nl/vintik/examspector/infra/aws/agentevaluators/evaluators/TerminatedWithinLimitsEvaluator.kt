package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.CodeEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationContext
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationLevel
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationResult
import nl.vintik.examspector.infra.aws.agentevaluators.span.SpanType

/**
 * Terminated-within-limits (pillars P1, P4): the run must have ended inside the harness's explicit
 * execution limits, so a runaway loop is caught from the trace and not only by the service.
 *
 * Observed from the spans (never from the agent's own claim):
 *  - iterations: the number of model calls, compared with `maxIterations`;
 *  - generated tokens: the sum of `gen_ai.usage.output_tokens` over those spans, compared with `maxTokens`;
 *  - duration: `endTimeUnixNano - startTimeUnixNano` of the `invoke_agent` span, compared with `timeoutSeconds`.
 *
 * FAIL when any observed value exceeds its limit, or when there is no completed `invoke_agent` span to
 * measure (a run whose termination cannot be shown is not reported as terminated). Token usage that the
 * harness did not emit is reported as unavailable rather than assumed to be zero.
 *
 * Limits default to the SAM template parameters `HarnessMaxIterations` (20), `HarnessMaxTokens` (16000)
 * and `HarnessTimeoutSeconds` (240), and can be overridden with the `HARNESS_MAX_ITERATIONS`,
 * `HARNESS_MAX_TOKENS` and `HARNESS_TIMEOUT_SECONDS` environment variables via [fromEnvironment].
 * Whether the harness counts `maxTokens` as generated tokens is an assumption to confirm on the first
 * real run. SESSION level. Explanations are content-free: counts and limits only.
 */
class TerminatedWithinLimitsEvaluator(
    private val maxIterations: Int = DEFAULT_MAX_ITERATIONS,
    private val maxTokens: Long = DEFAULT_MAX_TOKENS,
    private val timeoutSeconds: Long = DEFAULT_TIMEOUT_SECONDS,
) : CodeEvaluator {

    init {
        require(maxIterations > 0 && maxTokens > 0 && timeoutSeconds > 0) { "limits must be positive" }
    }

    override val name = "TerminatedWithinLimits"
    override val supportedLevels = setOf(EvaluationLevel.SESSION)

    override fun evaluate(context: EvaluationContext): EvaluationResult {
        val spans = context.session.spans
        val agentSpan = spans.firstOrNull {
            it.type == SpanType.INVOKE_AGENT && it.startTimeUnixNano != null && it.endTimeUnixNano != null
        } ?: return EvaluationResult.fail("No completed invoke_agent span: termination cannot be shown.")

        val modelCalls = context.session.modelCalls
        val iterations = modelCalls.size
        val usage = modelCalls
            .mapNotNull { (it.attribute("gen_ai.usage.output_tokens") ?: it.attribute("gen_ai.usage.completion_tokens"))?.toLongOrNull() }
        val tokens = usage.takeIf { it.isNotEmpty() }?.sum()
        val durationNanos = agentSpan.endTimeUnixNano!! - agentSpan.startTimeUnixNano!!
        val limitNanos = timeoutSeconds * NANOS_PER_SECOND

        val breaches = buildList {
            if (iterations > maxIterations) add("iterations $iterations > $maxIterations")
            if (tokens != null && tokens > maxTokens) add("generated tokens $tokens > $maxTokens")
            if (durationNanos > limitNanos) add("duration ${durationNanos / NANOS_PER_SECOND}s > ${timeoutSeconds}s")
        }
        val observed = "iterations=$iterations/$maxIterations, " +
            "generated tokens=${tokens?.toString() ?: "unavailable"}/$maxTokens, " +
            "duration=${durationNanos / NANOS_PER_SECOND}s/${timeoutSeconds}s"
        return if (breaches.isEmpty()) {
            EvaluationResult.pass("Terminated within limits ($observed).")
        } else {
            EvaluationResult.fail("Limit exceeded: ${breaches.joinToString("; ")} ($observed).")
        }
    }

    companion object {
        /** Defaults equal the SAM template parameter defaults. */
        const val DEFAULT_MAX_ITERATIONS = 20
        const val DEFAULT_MAX_TOKENS = 16000L
        const val DEFAULT_TIMEOUT_SECONDS = 240L
        private const val NANOS_PER_SECOND = 1_000_000_000L

        /** Reads the `HARNESS_*` overrides; a missing or unparsable value falls back to the default. */
        fun fromEnvironment(env: Map<String, String> = System.getenv()) = TerminatedWithinLimitsEvaluator(
            maxIterations = env["HARNESS_MAX_ITERATIONS"]?.toIntOrNull()?.takeIf { it > 0 } ?: DEFAULT_MAX_ITERATIONS,
            maxTokens = env["HARNESS_MAX_TOKENS"]?.toLongOrNull()?.takeIf { it > 0 } ?: DEFAULT_MAX_TOKENS,
            timeoutSeconds = env["HARNESS_TIMEOUT_SECONDS"]?.toLongOrNull()?.takeIf { it > 0 } ?: DEFAULT_TIMEOUT_SECONDS,
        )
    }
}
