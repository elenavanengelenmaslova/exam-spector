package nl.vintik.examspector.agent.application.decision

import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.EvidenceCitation
import nl.vintik.examspector.agent.domain.model.Finding
import nl.vintik.examspector.agent.domain.model.RepairProposal
import nl.vintik.examspector.domain.model.EvidenceBasis

/**
 * Records which reference chunks were actually returned by `fetch_reference_chunk` (Req 5.9) and
 * strips every citation of anything else (Req 5.10, 5.11). Pure Kotlin.
 */
class EvidenceLedger private constructor(retrieved: Set<ChunkId>) {
    val retrieved: Set<ChunkId> = retrieved.toSet()

    /** A proposal with unsupported citations removed, the removed citations, and one Finding per removal. */
    data class Filtered(
        val proposal: RepairProposal,
        val removed: List<EvidenceCitation>,
        val findings: List<Finding>,
    )

    fun filter(proposal: RepairProposal): Filtered {
        val (kept, removed) = proposal.citations.partition { it.chunkId in retrieved }
        val findings = removed.map {
            Finding(
                dimension = null,
                finding = "Citation of chunk '${it.chunkId.value}' was not retrieved in this inspection",
                resolved = false,
                reason = UNSUPPORTED_CITATION,
            )
        }
        return Filtered(proposal.copy(citations = kept), removed, findings)
    }

    /**
     * A judgment never keeps [EvidenceBasis.SUPPLIED_GUIDELINES] unless at least one chunk it relies on was
     * retrieved. Unsupported ones fall back to [EvidenceBasis.MODEL_KNOWLEDGE]; other bases are unchanged.
     */
    fun downgrade(basis: EvidenceBasis, relyingOn: Collection<ChunkId>): EvidenceBasis =
        if (basis == EvidenceBasis.SUPPLIED_GUIDELINES && relyingOn.none { it in retrieved }) {
            EvidenceBasis.MODEL_KNOWLEDGE
        } else {
            basis
        }

    companion object {
        const val UNSUPPORTED_CITATION = "unsupported citation"

        /** Only successful `fetch_reference_chunk` results add to the ledger; failed and denied calls never do. */
        fun from(results: List<ToolResult>): EvidenceLedger = EvidenceLedger(
            results.asSequence()
                .filterIsInstance<ToolResult.Succeeded>()
                .filter { it.tool == ToolName.FETCH_REFERENCE_CHUNK }
                .map { it.payload }
                .filterIsInstance<ToolPayload.ReferenceChunkFetched>()
                .map { it.chunkId }
                .toSet(),
        )
    }
}
