package nl.vintik.examspector.agent.application.decision

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.EvidenceCitation
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EvidenceLedgerProperty {
    private val ids: Arbitrary<ChunkId> = Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(3).map { ChunkId(it) }

    @Provide
    fun citations(): Arbitrary<List<EvidenceCitation>> =
        ids.map { EvidenceCitation(it, "claim") }.list().ofMaxSize(12)

    @Provide
    fun results(): Arbitrary<List<ToolResult>> {
        val tools = Arbitraries.of(*ToolName.values())
        val succeeded = Arbitraries.oneOf(
            ids.map<ToolResult> { ToolResult.Succeeded(ToolName.FETCH_REFERENCE_CHUNK, ToolPayload.ReferenceChunkFetched(it)) },
            tools.map<ToolResult> { ToolResult.Succeeded(it, ToolPayload.Opaque) },
        )
        val failed = tools.map<ToolResult> { ToolResult.Failed(it, FailureReason.INTERNAL) }
        val denied = tools.map<ToolResult> { ToolResult.Denied(it) }
        return Arbitraries.oneOf(succeeded, failed, denied).list().ofMaxSize(12)
    }

    /**
     * Property 5: Evidence ledger filtering.
     * **Validates: Requirements 5.9, 5.10, 5.11**
     */
    @Property(tries = 200)
    fun `every surviving citation is in the ledger and every removed one produced a finding`(
        @ForAll("results") results: List<ToolResult>,
        @ForAll("citations") citations: List<EvidenceCitation>,
    ) {
        val ledger = EvidenceLedger.from(results)
        val filtered = ledger.filter(sampleProposal(citations))
        assertTrue(filtered.proposal.citations.all { it.chunkId in ledger.retrieved })
        assertTrue(filtered.removed.none { it.chunkId in ledger.retrieved })
        assertEquals(filtered.removed.size, filtered.findings.size)
        assertTrue(filtered.findings.all { it.reason == "unsupported citation" && !it.resolved })
        assertEquals(citations.size, filtered.proposal.citations.size + filtered.removed.size)
    }

    /** **Validates: Requirements 5.9** */
    @Property(tries = 100)
    fun `failed and denied calls never add to the ledger`(@ForAll("results") results: List<ToolResult>) {
        val onlySuccess = results.filterIsInstance<ToolResult.Succeeded>()
        assertEquals(EvidenceLedger.from(onlySuccess).retrieved, EvidenceLedger.from(results).retrieved)
    }
}
