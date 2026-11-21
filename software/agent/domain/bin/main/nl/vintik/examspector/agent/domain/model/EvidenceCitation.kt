package nl.vintik.examspector.agent.domain.model

import kotlinx.serialization.Serializable

/** A claim in a proposal and the reference chunk said to support it (Req 4.4). */
@Serializable
data class EvidenceCitation(
    val chunkId: ChunkId,
    val supports: String,
)
