package nl.vintik.examspector.agent.application.decision

import nl.vintik.examspector.agent.domain.model.ChunkId

/**
 * The set of reference chunk ids supplied with one inspection: all that inspection may read.
 * Pure Kotlin; holds no state beyond the immutable id set (Req 5.13).
 */
class ReviewScope(chunkIds: Set<ChunkId>) {
    private val chunkIds: Set<ChunkId> = chunkIds.toSet()

    /** Every chunk id supplied with the inspection. */
    val ids: Set<ChunkId> get() = chunkIds

    fun contains(id: ChunkId): Boolean = id in chunkIds
}
