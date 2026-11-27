package nl.vintik.examspector.infra.aws.agentorchestrator

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import nl.vintik.examspector.agent.domain.model.InspectionReport
import nl.vintik.examspector.infra.aws.api.dto.AnswerOptionDto
import nl.vintik.examspector.infra.aws.api.dto.ExamContextDto

/**
 * Public request body for `POST /v1/inspections`: the inherited review question plus reference chunks.
 *
 * Deliberately declares **no** Harness_Override field (model, system prompt, tools, `allowedTools`,
 * `maxIterations`, `maxTokens`, `timeoutSeconds`, temperature, `actorId`, session ids, ...). The decoder
 * uses `ignoreUnknownKeys = true`, so any such field in the body is dropped by construction and can never
 * be forwarded to the harness (Req 10.1, 10.2).
 *
 * Every scalar is nullable with a `null` default so an absent field surfaces as a field-naming
 * validation error rather than a parse failure.
 */
@Serializable
data class InspectionRequest(
    val stem: String? = null,
    val options: List<AnswerOptionDto>? = null,
    val format: String? = null,
    val examContext: ExamContextDto? = null,
    val referenceChunks: List<ReferenceChunkDto>? = null,
)

/** One caller-supplied reference chunk. [chunkId] is the caller's id; [text] is untrusted data. */
@Serializable
data class ReferenceChunkDto(
    val chunkId: String? = null,
    val text: String? = null,
    val source: String? = null,
)

/** `202` body of `POST /v1/inspections`. */
@Serializable
data class InspectionAcceptedResponse(
    val inspectionId: String,
    val status: String,
)

/**
 * `200` body of `GET /v1/inspections/{id}`; [report] only once completed, [failureReason] only once failed.
 * [sessionId] is the opaque server-generated runtime session id (a correlation id, not a credential), present
 * once the harness run started; [stopReason] is the observed harness stop reason, present once the run ended.
 */
@Serializable
data class InspectionStatusResponse(
    val inspectionId: String,
    val status: String,
    val report: InspectionReport? = null,
    val failureReason: String? = null,
    val sessionId: String? = null,
    val stopReason: String? = null,
)

/** Uniform error envelope: exactly one field, never any internal detail. */
@Serializable
internal data class InspectionErrorResponse(val error: String)

/**
 * Shared [Json] for request parsing and response encoding. `ignoreUnknownKeys` drops Harness_Override
 * fields; `explicitNulls = false` omits absent optional response fields.
 */
internal val inspectionJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}
