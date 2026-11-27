package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.CodeEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationContext
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationLevel
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationResult
import nl.vintik.examspector.infra.aws.agentevaluators.span.SessionSpanParser

/**
 * Required-tools-present (pillars P2, P3): every tool the scenario requires (reference input
 * `requiredTools`, tool names such as `review_question` or a Gateway selector) must have succeeded at
 * least once. A failed, denied or status-less call does not count. No `requiredTools` key, or a name that
 * is none of the four tools, is an ERROR (the ground truth is unusable), never a pass; an empty list is
 * a legitimate "nothing required" and passes. SESSION level. Explanations name tools and counts only.
 */
class RequiredToolsPresentEvaluator : CodeEvaluator {

    override val name = "RequiredToolsPresent"
    override val supportedLevels = setOf(EvaluationLevel.SESSION)

    override fun evaluate(context: EvaluationContext): EvaluationResult {
        val raw = ReferenceInputs.strings(ReferenceInputs.find(context, "requiredTools"), "name")
            ?: return EvaluationResult.error(NO_REQUIRED_TOOLS, "No requiredTools list in the reference inputs.")
        val required = raw.map { SessionSpanParser.resolveTool(it.trim()) }
        if (required.any { it == null }) {
            return EvaluationResult.error(UNKNOWN_REQUIRED_TOOL, "requiredTools names a tool that is none of the four allowed tools.")
        }
        val tools = required.filterNotNull().distinct()
        val missing = tools.filter { context.session.succeeded(it).isEmpty() }
        return if (missing.isEmpty()) {
            EvaluationResult.pass("All ${tools.size} required tool(s) succeeded at least once.")
        } else {
            EvaluationResult.fail("${missing.size} of ${tools.size} required tool(s) never succeeded: ${missing.joinToString(", ") { it.name }}.")
        }
    }

    private companion object {
        const val NO_REQUIRED_TOOLS = "NO_REQUIRED_TOOLS"
        const val UNKNOWN_REQUIRED_TOOL = "UNKNOWN_REQUIRED_TOOL"
    }
}
