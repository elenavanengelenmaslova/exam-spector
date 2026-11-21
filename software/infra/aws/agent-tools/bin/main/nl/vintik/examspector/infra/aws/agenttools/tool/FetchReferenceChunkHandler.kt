package nl.vintik.examspector.infra.aws.agenttools.tool

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.agent.application.decision.ToolPayload
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.ReferenceChunkPort
import nl.vintik.examspector.agent.domain.model.ChunkId

/** Tool input: the two parts of the composite key. Both are format-checked before any store access. */
@Serializable
data class FetchReferenceChunkInput(
    val inspectionId: String,
    val chunkId: String,
)

/** The chunk text is untrusted data returned to the agent as a tool result; it is never logged. */
@Serializable
data class FetchReferenceChunkOutput(
    val chunkId: String,
    val text: String,
    val source: String? = null,
) {
    /** What the runner's decision core observes: the chunk id only, never the text. */
    fun toPayload(): ToolPayload = ToolPayload.ReferenceChunkFetched(ChunkId(chunkId))
}

/**
 * `fetch_reference_chunk`: one exact-key read of `(INSPECTION#<id>, CHUNK#<chunkId>)` through
 * [ReferenceChunkPort]. Scope is the store key, not this code: a chunk that does not exist and a chunk
 * belonging to another inspection are the same absent key, and both return the same fixed, content-free
 * `FAILED / NOT_FOUND` (Req 6.3, 6.4, 6.15). There is no listing path.
 */
class FetchReferenceChunkHandler(
    private val chunks: ReferenceChunkPort,
) : ToolHandler<FetchReferenceChunkInput, FetchReferenceChunkOutput>(
    toolName = ToolName.FETCH_REFERENCE_CHUNK,
    input = FetchReferenceChunkInput.serializer(),
    output = FetchReferenceChunkOutput.serializer(),
) {
    override fun execute(args: FetchReferenceChunkInput): ToolResponse<FetchReferenceChunkOutput> {
        if (!INSPECTION_ID_FORMAT.matches(args.inspectionId) || !CHUNK_ID_FORMAT.matches(args.chunkId)) {
            return ToolResponse.failed(FailureReason.INVALID_ARGUMENTS)
        }
        val chunk = runBlocking { chunks.chunk(InspectionId(args.inspectionId), ChunkId(args.chunkId)) }
            ?: return ToolResponse.failed(FailureReason.NOT_FOUND)
        return ToolResponse.Succeeded(
            FetchReferenceChunkOutput(chunkId = chunk.chunkId.value, text = chunk.text, source = chunk.source),
        )
    }

    companion object {
        /** At least 128 bits of base64url randomness is 22 characters; the upper bound only limits input size. */
        val INSPECTION_ID_FORMAT = Regex("^[A-Za-z0-9_-]{22,64}$")

        /** Caller-supplied chunk ids: short, no key-separator or whitespace characters. */
        val CHUNK_ID_FORMAT = Regex("^[A-Za-z0-9._-]{1,64}$")
    }
}
