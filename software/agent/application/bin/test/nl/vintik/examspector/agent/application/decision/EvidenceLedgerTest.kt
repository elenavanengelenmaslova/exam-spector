package nl.vintik.examspector.agent.application.decision

import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.EvidenceCitation
import nl.vintik.examspector.domain.model.EvidenceBasis
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EvidenceLedgerTest {
    private fun fetched(id: String) =
        ToolResult.Succeeded(ToolName.FETCH_REFERENCE_CHUNK, ToolPayload.ReferenceChunkFetched(ChunkId(id)))

    @Test
    fun `only successful fetches are recorded`() {
        val ledger = EvidenceLedger.from(
            listOf(
                fetched("a"),
                ToolResult.Failed(ToolName.FETCH_REFERENCE_CHUNK, FailureReason.NOT_FOUND),
                ToolResult.Denied(ToolName.FETCH_REFERENCE_CHUNK),
                ToolResult.Succeeded(ToolName.REVIEW_QUESTION, ToolPayload.Opaque),
            ),
        )
        assertEquals(setOf(ChunkId("a")), ledger.retrieved)
    }

    @Test
    fun `no results yields an empty ledger`() {
        assertTrue(EvidenceLedger.from(emptyList()).retrieved.isEmpty())
    }

    @Test
    fun `unsupported citations are stripped and raise a finding`() {
        val ledger = EvidenceLedger.from(listOf(fetched("a")))
        val ok = EvidenceCitation(ChunkId("a"), "x")
        val bad = EvidenceCitation(ChunkId("b"), "y")
        val result = ledger.filter(sampleProposal(listOf(ok, bad)))
        assertEquals(listOf(ok), result.proposal.citations)
        assertEquals(listOf(bad), result.removed)
        assertEquals(1, result.findings.size)
        assertEquals("unsupported citation", result.findings.single().reason)
        assertTrue(!result.findings.single().resolved)
    }

    @Test
    fun `basis is downgraded unless a retrieved chunk supports it`() {
        val ledger = EvidenceLedger.from(listOf(fetched("a")))
        assertEquals(EvidenceBasis.MODEL_KNOWLEDGE, ledger.downgrade(EvidenceBasis.SUPPLIED_GUIDELINES, listOf(ChunkId("b"))))
        assertEquals(EvidenceBasis.MODEL_KNOWLEDGE, ledger.downgrade(EvidenceBasis.SUPPLIED_GUIDELINES, emptyList()))
        assertEquals(EvidenceBasis.SUPPLIED_GUIDELINES, ledger.downgrade(EvidenceBasis.SUPPLIED_GUIDELINES, listOf(ChunkId("a"))))
        assertEquals(EvidenceBasis.INSUFFICIENT_BASIS, ledger.downgrade(EvidenceBasis.INSUFFICIENT_BASIS, emptyList()))
        assertEquals(EvidenceBasis.MODEL_KNOWLEDGE, ledger.downgrade(EvidenceBasis.MODEL_KNOWLEDGE, listOf(ChunkId("a"))))
    }
}
