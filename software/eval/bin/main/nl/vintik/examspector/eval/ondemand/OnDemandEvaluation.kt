package nl.vintik.examspector.eval.ondemand

import kotlinx.coroutines.CancellationException
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.cost.CostRole
import nl.vintik.examspector.eval.cost.Phase
import nl.vintik.examspector.eval.cost.UsageRecord
import nl.vintik.examspector.eval.cost.toUsageRecord
import nl.vintik.examspector.eval.harness.EvaluationLevel
import nl.vintik.examspector.eval.harness.EvaluationPort
import nl.vintik.examspector.eval.harness.EvaluationRequest
import nl.vintik.examspector.eval.harness.EvaluationResult

/**
 * Build-time, on-demand evaluation: one synchronous `Evaluate` call per batch of up to
 * [MAX_TARGETS] entities. Implements the harness [EvaluationPort], so [nl.vintik.examspector.eval.harness.SubmitAndCollect]
 * uses it unchanged.
 *
 * - SESSION: no target. TRACE: `traceIds` taken from the spans. TOOL_CALL: `spanIds` of the tool spans.
 * - A level with nothing to target returns an error result: evaluating without a target would let the
 *   service pick its own default entities, and "nothing evaluated" must never read as a pass.
 * - Every failure (bad evaluator id, bad reference, call failure) is an error result, never a score.
 * - Judge usage reported by the service is recorded in [ledger] under [phase] with role JUDGE. Results
 *   from `Builtin.*` evaluators that report no usage are recorded as unavailable, not as zero; code-based
 *   evaluators run no model, so they add no judge record.
 *
 * Content-free: no logging; error messages name the problem, never span or reference content.
 */
class OnDemandEvaluation(
    private val gateway: OnDemandEvaluateGateway,
    private val ledger: CostLedger? = null,
    private val phase: Phase = Phase("judge"),
) : EvaluationPort {

    override suspend fun evaluate(request: EvaluationRequest): List<EvaluationResult> {
        val id = request.evaluatorId
        if (id.length > 111 || !EVALUATOR_ID.matches(id)) return listOf(error(id, "INVALID_EVALUATOR_ID", "evaluator id does not match the API pattern"))
        if (request.spans.isEmpty()) return listOf(error(id, "NO_SPANS", "no spans to evaluate"))
        val references = OnDemandReferences.map(request.reference, request.spans).getOrElse {
            return listOf(error(id, "INVALID_REFERENCE", it.message ?: "invalid reference"))
        }
        val targets = targets(request) ?: return listOf(error(id, "NO_TARGET", "no ${request.level} entities found in the spans"))

        val results = targets.flatMap { target ->
            try {
                gateway.evaluate(OnDemandEvaluateCall(id, request.spans, target, references))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                listOf(error(id, "EVALUATION_CALL_FAILED", e::class.simpleName ?: "call failed"))
            }
        }
        results.forEach(::recordCost)
        return results
    }

    /** Null when the level has nothing to target. */
    private fun targets(request: EvaluationRequest): List<OnDemandTarget>? = when (request.level) {
        EvaluationLevel.SESSION -> listOf(OnDemandTarget.Session)
        EvaluationLevel.TRACE -> OnDemandSpans.traceIds(request.spans).chunked(MAX_TARGETS).map(OnDemandTarget::Traces)
        EvaluationLevel.TOOL_CALL -> OnDemandSpans.toolSpanIds(request.spans).chunked(MAX_TARGETS).map(OnDemandTarget::Spans)
    }.takeIf { it.isNotEmpty() }

    private fun recordCost(result: EvaluationResult) {
        val book = ledger ?: return
        if (result.tokenUsage != null) {
            book.record(result.toUsageRecord(CostRole.JUDGE, phase))
        } else if (!result.isError && result.evaluatorId.startsWith("Builtin.")) {
            book.record(UsageRecord(CostRole.JUDGE, phase, usage = null))
        }
    }

    private fun error(evaluatorId: String, code: String, message: String) =
        EvaluationResult(evaluatorId, null, null, null, errorCode = code, errorMessage = message)

    companion object {
        /** API limit: 1..10 ids per `evaluationTarget`. */
        const val MAX_TARGETS = 10

        /** Evaluator id pattern from the `Evaluate` API reference (max length 111 is implied by it). */
        val EVALUATOR_ID = Regex("""(Builtin\.[a-zA-Z0-9._-]+|ThirdParty\.[a-zA-Z0-9_-]+\.[a-zA-Z0-9_-]+|[a-zA-Z][a-zA-Z0-9-_]{0,99}-[a-zA-Z0-9]{10})""")
    }
}
