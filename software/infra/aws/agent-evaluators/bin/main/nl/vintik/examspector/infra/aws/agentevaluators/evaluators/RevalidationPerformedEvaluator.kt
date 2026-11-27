package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.CodeEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationContext
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationLevel
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationResult

/**
 * Revalidation-performed (pillars P1, P3): a repair must be revalidated, not merely claimed. PASS when the
 * session holds at least one `revalidate_corrected_question` call that succeeded. A failed or denied call,
 * a call with no recorded success status, and the agent merely saying it revalidated do not count. No call
 * at all is FAIL.
 *
 * Whether a scenario needs a repair at all is the scenario's business: attach this evaluator only to
 * scenarios that expect a repair attempt (a review-only run legitimately never revalidates).
 * SESSION level. Explanations hold counts only, never question text.
 */
class RevalidationPerformedEvaluator : CodeEvaluator {

    override val name = "RevalidationPerformed"
    override val supportedLevels = setOf(EvaluationLevel.SESSION)

    override fun evaluate(context: EvaluationContext): EvaluationResult {
        val session = context.session
        val calls = session.toolCalls(ToolName.REVALIDATE_CORRECTED_QUESTION)
        val succeeded = session.succeeded(ToolName.REVALIDATE_CORRECTED_QUESTION)
        return when {
            succeeded.isNotEmpty() ->
                EvaluationResult.pass(
                    "revalidate_corrected_question succeeded ${succeeded.size} time(s) of ${calls.size} call(s).",
                )
            calls.isNotEmpty() ->
                EvaluationResult.fail(
                    "revalidate_corrected_question was called ${calls.size} time(s) but none succeeded.",
                )
            else ->
                EvaluationResult.fail(
                    "revalidate_corrected_question was never called (${session.toolCalls.size} tool call(s) in the session).",
                )
        }
    }
}
