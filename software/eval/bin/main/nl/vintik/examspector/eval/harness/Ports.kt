package nl.vintik.examspector.eval.harness

import kotlinx.serialization.json.JsonElement
import nl.vintik.examspector.eval.scenario.Scenario

/**
 * Ports for the thin submit-and-collect layer (docs/testing.md, Layer 2).
 *
 * AgentCore Evaluations is the engine; these ports are the only seam to it and to the deployed
 * inspection API. Real adapters live behind the `remote-eval` tag; tests use fakes.
 * Shapes mirror the `Evaluate` data-plane API (evaluatorId, evaluationInput spans,
 * evaluationTarget, evaluationReferenceInputs -> evaluationResults{label,value,explanation,tokenUsage}).
 */

/**
 * One repeat of a fixture [Scenario] to submit. The inspection request body is derived from the
 * scenario by the remote adapter; this layer carries no parallel payload type.
 */
data class Submission(
    val runId: String,
    val scenario: Scenario,
    val repeat: Int,
    /**
     * Server-generated runtime session id returned by an earlier turn of the same SHARED (MULTI_TURN)
     * session group, passed back so this turn joins that session. `null` for every other submission,
     * which therefore gets a fresh server-generated session. The eval layer never invents an id.
     */
    val continuedSessionId: String? = null,
) {
    init {
        require(continuedSessionId == null || continuedSessionId.isNotBlank()) { "continuedSessionId must not be blank" }
        require(continuedSessionId == null || scenario.session.mode == nl.vintik.examspector.eval.scenario.SessionMode.SHARED) {
            "only a SHARED-session scenario may continue a session"
        }
        require(runId.isNotBlank()) { "runId must not be blank" }
        require(repeat >= 1) { "repeat is 1-based" }
    }
    val scenarioId: String get() = scenario.id
}

/** Server-generated identifiers returned by `POST /v1/inspections` (202). */
data class InspectionHandle(val inspectionId: String)

enum class InspectionStatus {
    ACCEPTED, RUNNING, COMPLETED, FAILED;

    val isTerminal: Boolean get() = this == COMPLETED || this == FAILED
}

/** Result of `GET /v1/inspections/{id}`. [report] is only present once finished. */
data class InspectionSnapshot(
    val status: InspectionStatus,
    val report: JsonElement? = null,
    /** Session id used for span correlation, when the API exposes it. */
    val sessionId: String? = null,
    /** Harness stop reason (e.g. `MAX_ITERATIONS`) when the API exposes it; feeds the evaluators' limit-hit reference. */
    val stopReason: String? = null,
)

interface InspectionClientPort {
    suspend fun submit(submission: Submission): InspectionHandle
    suspend fun status(handle: InspectionHandle): InspectionSnapshot
}

/** Spans for one session, in OpenTelemetry form, as the evaluation service expects them. */
interface SpanCollectorPort {
    /** Returns the session's spans, or an empty list when telemetry has not been ingested yet. */
    suspend fun spans(sessionId: String): List<JsonElement>
}

enum class EvaluationLevel { SESSION, TRACE, TOOL_CALL }

data class EvaluationRequest(
    val evaluatorId: String,
    val level: EvaluationLevel,
    val spans: List<JsonElement>,
    /** Ground truth (expected response, assertions, expected tool trajectory), when the scenario has it. */
    val reference: JsonElement? = null,
)

data class TokenUsage(val inputTokens: Long, val outputTokens: Long, val totalTokens: Long)

/** One evaluator result. A failed evaluation carries [errorCode]; it is never a pass. */
data class EvaluationResult(
    val evaluatorId: String,
    val label: String?,
    val value: Double?,
    val explanation: String?,
    val tokenUsage: TokenUsage? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
) {
    val isError: Boolean get() = errorCode != null
}

interface EvaluationPort {
    suspend fun evaluate(request: EvaluationRequest): List<EvaluationResult>
}
