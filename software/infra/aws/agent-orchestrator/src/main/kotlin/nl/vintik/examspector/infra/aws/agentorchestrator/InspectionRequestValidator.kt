package nl.vintik.examspector.infra.aws.agentorchestrator

import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.infra.aws.api.dto.ReviewRequest
import nl.vintik.examspector.infra.aws.api.mapping.RequestMapper
import nl.vintik.examspector.infra.aws.api.validation.ReviewRequestValidator
import nl.vintik.examspector.infra.aws.api.validation.ValidationResult

/** Outcome of validating an [InspectionRequest]. Nothing is persisted before a [Valid] result exists. */
internal sealed interface InspectionValidation {
    /** The question (mapped to the domain) and the reference chunks, ready to persist. */
    data class Valid(val question: QuestionUnderReview, val chunks: List<ReferenceChunk>) : InspectionValidation

    /** [message] names the offending field or rule by position; it never contains payload content. */
    data class Invalid(val message: String) : InspectionValidation
}

/**
 * First-failure-wins validation of an [InspectionRequest].
 *
 * The question part is the inherited [ReviewRequestValidator], unchanged. The reference-chunk part adds:
 * a maximum count, a maximum size per chunk, unique chunk ids matching the Chunk_Id format, and non-blank
 * text. Error messages identify a chunk by its index only, never by its id or text.
 */
internal object InspectionRequestValidator {

    const val CHUNKS_MAX = 20
    const val CHUNK_TEXT_MAX = 20_000
    const val CHUNK_SOURCE_MAX = 500

    /** Same shape as the `fetch_reference_chunk` tool's chunkId format, so every accepted id is fetchable. */
    val CHUNK_ID_FORMAT = Regex("^[A-Za-z0-9._-]{1,64}$")

    fun validate(request: InspectionRequest): InspectionValidation {
        val review = ReviewRequest(request.stem, request.options, request.format, request.examContext)
        val validated = when (val result = ReviewRequestValidator.validate(review)) {
            is ValidationResult.Invalid -> return InspectionValidation.Invalid(result.message)
            is ValidationResult.Valid -> result.request
        }
        val chunks = when (val result = validateChunks(request.referenceChunks)) {
            is ChunkResult.Invalid -> return InspectionValidation.Invalid(result.message)
            is ChunkResult.Ok -> result.chunks
        }
        return InspectionValidation.Valid(RequestMapper.toDomain(validated), chunks)
    }

    private sealed interface ChunkResult {
        data class Ok(val chunks: List<ReferenceChunk>) : ChunkResult
        data class Invalid(val message: String) : ChunkResult
    }

    private fun validateChunks(chunks: List<ReferenceChunkDto>?): ChunkResult {
        if (chunks == null) return ChunkResult.Ok(emptyList())
        if (chunks.size > CHUNKS_MAX) {
            return ChunkResult.Invalid("Reference chunks must contain at most $CHUNKS_MAX entries.")
        }
        val seen = mutableSetOf<String>()
        val accepted = chunks.mapIndexed { index, chunk ->
            val id = chunk.chunkId
            if (id == null || !CHUNK_ID_FORMAT.matches(id)) {
                return ChunkResult.Invalid(
                    "Reference chunk at index $index must have a chunkId of 1 to 64 characters from A-Z, a-z, 0-9, '.', '_' and '-'.",
                )
            }
            if (!seen.add(id)) {
                return ChunkResult.Invalid("Reference chunk at index $index repeats an earlier chunkId.")
            }
            val text = chunk.text
            if (text == null || text.isBlank() || text.length > CHUNK_TEXT_MAX) {
                return ChunkResult.Invalid(
                    "Reference chunk at index $index must have non-blank text of at most $CHUNK_TEXT_MAX characters.",
                )
            }
            val source = chunk.source
            if (source != null && (source.isBlank() || source.length > CHUNK_SOURCE_MAX)) {
                return ChunkResult.Invalid(
                    "Reference chunk at index $index must have a source of 1 to $CHUNK_SOURCE_MAX characters when present.",
                )
            }
            ReferenceChunk(chunkId = ChunkId(id), text = text, source = source)
        }
        return ChunkResult.Ok(accepted)
    }
}
