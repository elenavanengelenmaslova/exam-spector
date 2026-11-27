package nl.vintik.examspector.infra.aws.agentorchestrator

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import nl.vintik.examspector.agent.application.port.AgentRequest
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.domain.model.ExamContext
import nl.vintik.examspector.domain.model.QuestionUnderReview

/**
 * Builds the [AgentRequest] purely from the stored [Inspection] and the scope's chunk ids (Req 10.1, 10.2,
 * 10.5). It takes no request DTO, so no caller field can influence the result; harness parameters come
 * only from the server-owned [HarnessConfig].
 *
 * The request carries the Inspection_Id, the question, exam context and chunk ids (never chunk text), so
 * every tool that needs an inspection id can be called for this inspection only (Req 1.7, 1.8). Scope is
 * still enforced by the store key and the GetItem-only role, not by this id.
 */
internal class AgentRequestBuilder(val config: HarnessConfig) {

    fun build(inspection: Inspection, chunkIds: List<ChunkId>): AgentRequest =
        AgentRequest(
            inspectionId = inspection.id,
            question = inspection.question,
            examContext = inspection.examContext,
            chunkIds = chunkIds,
        )

    /**
     * The harness user message: structured JSON data. Question content is untrusted data and is never
     * part of a system prompt; this string is sent only as user-message content.
     */
    fun userMessage(request: AgentRequest): String =
        messageJson.encodeToString(
            UserMessage(
                request.inspectionId.value,
                request.question,
                request.examContext,
                request.chunkIds.map { it.value },
            ),
        )

    @Serializable
    private data class UserMessage(
        val inspectionId: String,
        val question: QuestionUnderReview,
        val examContext: ExamContext? = null,
        val chunkIds: List<String>,
    )

    private companion object {
        val messageJson = Json { explicitNulls = false }
    }
}
