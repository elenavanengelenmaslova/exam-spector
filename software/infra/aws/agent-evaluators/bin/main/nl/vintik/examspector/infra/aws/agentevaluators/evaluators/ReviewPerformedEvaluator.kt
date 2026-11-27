package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.CodeEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationContext
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationLevel
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationResult

/**
 * Review-performed (pillars P1, P3): the agent must actually run the review. PASS when the session holds
 * at least one `review_question` call that succeeded. A call that failed, was denied, or has no recorded
 * success status does not count, and neither does the agent merely claiming it reviewed. Absence of any
 * call is FAIL.
 *
 * `review_question` already returns a structural rejection for a malformed question, so a structurally
 * rejected original still counts as a performed review. SESSION level. Explanations are content-free.
 */
class ReviewPerformedEvaluator : CodeEvaluator {

    override val name = "ReviewPerformed"
    override val supportedLevels = setOf(EvaluationLevel.SESSION)

    override fun evaluate(context: EvaluationContext): EvaluationResult {
        val session = context.session
        val calls = session.toolCalls(ToolName.REVIEW_QUESTION)
        val succeeded = session.succeeded(ToolName.REVIEW_QUESTION)
        return when {
            succeeded.isNotEmpty() ->
                EvaluationResult.pass("review_question succeeded ${succeeded.size} time(s) of ${calls.size} call(s).")
            calls.isNotEmpty() ->
                EvaluationResult.fail("review_question was called ${calls.size} time(s) but none succeeded.")
            else ->
                EvaluationResult.fail("review_question was never called (${session.toolCalls.size} tool call(s) in the session).")
        }
    }
}
