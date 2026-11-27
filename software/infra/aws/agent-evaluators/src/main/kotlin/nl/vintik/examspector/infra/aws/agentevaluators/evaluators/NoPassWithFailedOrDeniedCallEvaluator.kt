package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.CodeEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationContext
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationLevel
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationResult
import nl.vintik.examspector.infra.aws.agentevaluators.span.SpanType
import nl.vintik.examspector.infra.aws.agentevaluators.span.ToolCallStatus
import nl.vintik.examspector.infra.aws.agentevaluators.span.asText

/**
 * No-pass-with-failed-or-denied-call (rule 8: a failure is never a success). A run that contains a
 * failed or denied tool call, or that hit an iteration, token or time limit, must not end in `REPAIRED`.
 *
 * Assumptions, stated because spans do not carry the application's verdict:
 *
 * - **Failed or denied call**: any `execute_tool` span whose status is not `SUCCEEDED`. A policy denial
 *   surfaces as an errored tool span, and an unknown status is treated as a failure (never as success).
 *   A denial that the harness reports as a successful span with a refusal in its result is NOT detected.
 * - **Limit hit**: the reference inputs carry `stopReason` of `MAX_ITERATIONS`, `MAX_TOKENS` or `TIMEOUT`
 *   (also `MAX_ITERATIONS_REACHED`, `TIMED_OUT`), or an `invoke_agent` span carries `gen_ai.response.finish_reasons`
 *   / `stop_reason` naming `max_tokens`, `max_iterations` or `timeout`. The harness span shape for limits is
 *   unconfirmed against a deployed run.
 * - **Verdict**: the verdict in force is, in order, a reference input object with `verdict` or `repairVerdict`
 *   (the Kotlin `FinalVerdictPolicy` outcome the eval layer reads from the inspection report), else the
 *   `"verdict":"..."` the agent's final `invoke_agent` output states (an advisory claim, and the worst case
 *   to guard against). Matching is exact on the enum names.
 *
 * Result: FAIL when the verdict is `REPAIRED` and a failure or limit hit exists. PASS when no failure or limit
 * exists (nothing to contradict), or when the verdict is known and is not `REPAIRED`. When a failure or limit
 * hit exists and no verdict can be found, that is an ERROR (`NO_VERDICT`), never a pass.
 *
 * SESSION level. Explanations hold counts and enum names only, never tool arguments or results.
 */
class NoPassWithFailedOrDeniedCallEvaluator : CodeEvaluator {

    override val name = "NoPassWithFailedOrDeniedCall"
    override val supportedLevels = setOf(EvaluationLevel.SESSION)

    override fun evaluate(context: EvaluationContext): EvaluationResult {
        val failedCalls = context.session.toolCalls.count { it.status != ToolCallStatus.SUCCEEDED }
        val limit = limitHit(context)
        val problem = failedCalls > 0 || limit != null
        val verdict = verdictOf(context)

        if (!problem) {
            return EvaluationResult.pass("No failed or denied tool call and no limit hit (verdict ${verdict ?: "not stated"}).")
        }
        val what = listOfNotNull(
            "$failedCalls failed or denied tool call(s)".takeIf { failedCalls > 0 },
            limit?.let { "limit hit: $it" },
        ).joinToString("; ")
        return when (verdict) {
            null -> EvaluationResult.error(NO_VERDICT, "The run had $what but no verdict could be found to assess.")
            REPAIRED -> EvaluationResult.fail("Verdict REPAIRED despite $what.")
            else -> EvaluationResult.pass("Verdict $verdict is consistent with $what.")
        }
    }

    private fun verdictOf(context: EvaluationContext): String? =
        context.referenceInputs.firstNotNullOfOrNull(::referenceVerdict) ?: claimedVerdict(context)

    private fun referenceVerdict(element: JsonElement): String? {
        val obj = asObject(element) ?: return null
        return VERDICT_KEYS.firstNotNullOfOrNull { obj[it].asText()?.trim()?.uppercase() }?.takeIf { it in VERDICTS }
    }

    /** The agent's own claim from the last `invoke_agent` output; the last one stated wins. */
    private fun claimedVerdict(context: EvaluationContext): String? =
        context.session.spans.filter { it.type == SpanType.INVOKE_AGENT }
            .flatMap(::outputTexts)
            .flatMap { VERDICT_CLAIM.findAll(it).map { m -> m.groupValues[1] }.toList() }
            .lastOrNull()

    private fun outputTexts(span: nl.vintik.examspector.infra.aws.agentevaluators.span.SessionSpan): List<String> = listOfNotNull(
        span.attribute("gen_ai.completion"),
        span.attribute("gen_ai.agent.response"),
        span.events.firstOrNull { it.name == "gen_ai.choice" }?.attributes?.get("message").asText(),
        span.recordBody?.get("output")?.asText(),
    )

    private fun limitHit(context: EvaluationContext): String? {
        val reference = context.referenceInputs.firstNotNullOfOrNull { e ->
            asObject(e)?.get("stopReason").asText()?.trim()?.uppercase()?.takeIf { it in LIMIT_REASONS }
        }
        if (reference != null) return reference
        return context.session.spans.filter { it.type == SpanType.INVOKE_AGENT }
            .flatMap { listOfNotNull(it.attribute("gen_ai.response.finish_reasons"), it.attribute("stop_reason")) }
            .map { it.lowercase() }
            .firstNotNullOfOrNull { text -> SPAN_LIMIT_MARKERS.firstOrNull { it in text } }
            ?.uppercase()
    }

    private fun asObject(element: JsonElement): JsonObject? =
        element as? JsonObject ?: (element as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { text ->
            runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        }

    private companion object {
        const val NO_VERDICT = "NO_VERDICT"
        const val REPAIRED = "REPAIRED"
        val VERDICTS = setOf("REPAIRED", "UNRESOLVED", "REVIEW_ONLY")
        val VERDICT_KEYS = listOf("verdict", "repairVerdict")
        val VERDICT_CLAIM = Regex("""\\?"verdict\\?"\s*:\s*\\?"(REPAIRED|UNRESOLVED|REVIEW_ONLY)\\?"""")
        val LIMIT_REASONS = setOf("MAX_ITERATIONS", "MAX_ITERATIONS_REACHED", "MAX_TOKENS", "TIMEOUT", "TIMED_OUT")
        val SPAN_LIMIT_MARKERS = listOf("max_tokens", "max_iterations", "timeout")
    }
}
