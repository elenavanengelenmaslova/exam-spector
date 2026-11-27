package nl.vintik.examspector.eval.ondemand

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import nl.vintik.examspector.eval.harness.EvaluationResult

/** Which entities of the session one `Evaluate` call scores. Mirrors the API's `evaluationTarget` union. */
sealed interface OnDemandTarget {
    /** No `evaluationTarget`: the service evaluates the single session in the input. */
    data object Session : OnDemandTarget

    /** `evaluationTarget.traceIds` (1..10 ids, 32 characters each). */
    data class Traces(val traceIds: List<String>) : OnDemandTarget

    /** `evaluationTarget.spanIds` (1..10 ids, 16 characters each). */
    data class Spans(val spanIds: List<String>) : OnDemandTarget
}

/**
 * One `evaluationReferenceInputs` entry (ground truth). Session-level: [assertions] and
 * [expectedTrajectory] with no [traceId]. Trace-level: [expectedResponse] with a [traceId].
 */
data class OnDemandReferenceInput(
    val sessionId: String,
    val traceId: String? = null,
    val assertions: List<String> = emptyList(),
    val expectedResponse: String? = null,
    val expectedTrajectory: List<String>? = null,
    /** Ground truth for the code-based evaluators (members of EvaluatorReferenceKeys); session level only. */
    val evaluatorInput: JsonObject? = null,
) {
    /**
     * [evaluatorInput] as `assertions[].text` strings, one JSON object `{"<key>": value}` per member.
     *
     * The Evaluate API's `EvaluationReferenceInput` has no free-form member: only `context`, `assertions`
     * (`{text}`, 1..100, each 1..100000 characters), `expectedResponse` and `expectedTrajectory`. Assertions
     * are the one place free text can travel to a code-based evaluator, so the ground truth rides there as
     * JSON text and the evaluator's protocol layer decodes it. One member per assertion keeps each under the
     * per-text limit. Only attach this to code-based evaluator calls: an LLM judge would read them as claims.
     */
    fun evaluatorAssertions(): List<String> =
        evaluatorInput?.map { (key, value) -> JsonObject(mapOf(key to value)).toString() }.orEmpty()
    companion object {
        /** API bound on `EvaluationContent.text`. */
        const val MAX_TEXT = 100_000
        /** API bound on `assertions` per reference input. */
        const val MAX_ASSERTIONS = 100
    }
}

/** One synchronous `Evaluate` request, already validated and size-bounded by [OnDemandEvaluation]. */
data class OnDemandEvaluateCall(
    val evaluatorId: String,
    val spans: List<JsonElement>,
    val target: OnDemandTarget,
    val references: List<OnDemandReferenceInput> = emptyList(),
)

/**
 * The single seam to the AgentCore data-plane `Evaluate` operation. The real adapter lives under
 * software/infra/aws (eval-aws); tests use fakes. It returns the service's results one-to-one
 * (partial failures included, as results carrying an error code) and throws only for a call-level failure.
 */
interface OnDemandEvaluateGateway {
    suspend fun evaluate(call: OnDemandEvaluateCall): List<EvaluationResult>
}

/** ServiceLoader hook so the env-gated remote eval can obtain the real gateway without a compile-time AWS dependency. */
interface OnDemandEvaluateGatewayFactory {
    fun create(): OnDemandEvaluateGateway
}
