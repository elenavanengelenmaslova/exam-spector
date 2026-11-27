package nl.vintik.examspector.agent.application.decision

import nl.vintik.examspector.agent.domain.model.ChunkId

/** The agent's whole tool surface: four read-only Gateway tools. ExamSpector only suggests. */
enum class ToolName {
    REVIEW_QUESTION,
    VALIDATE_QUESTION_STRUCTURE,
    FETCH_REFERENCE_CHUNK,
    REVALIDATE_CORRECTED_QUESTION,
}

/** Content-free reason a tool call failed. */
enum class FailureReason { INVALID_ARGUMENTS, NOT_FOUND, TIMEOUT, INTERNAL, DENIED }

/** What a successful tool call returned, as observed by the runner. Content-free by design. */
sealed interface ToolPayload {
    /** `fetch_reference_chunk` returned this chunk. */
    data class ReferenceChunkFetched(val chunkId: ChunkId) : ToolPayload

    /** A success whose payload the decision core does not inspect. */
    data object Opaque : ToolPayload
}

/** One tool call outcome observed by the runner. The agent's own claims never become a [ToolResult]. */
sealed interface ToolResult {
    val tool: ToolName

    data class Succeeded(override val tool: ToolName, val payload: ToolPayload) : ToolResult
    data class Failed(override val tool: ToolName, val reason: FailureReason) : ToolResult

    /** Policy denial. */
    data class Denied(override val tool: ToolName) : ToolResult
}
