package nl.vintik.examspector.agent.application.decision

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.Tag
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.EvidenceCitation
import nl.vintik.examspector.agent.domain.model.ProposalId
import nl.vintik.examspector.agent.domain.model.ProposedOption
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.QuestionChange
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@Tag("Property 16")
class CitationsSubsetOfRetrievedProperty {
    private val original = QuestionUnderReview(
        stem = "Original?",
        options = listOf(QuestionOption("a", "A", true, "why a"), QuestionOption("b", "B", false, "why b")),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )
    private val proposed = ProposedQuestion(
        stem = "Better?",
        options = listOf(ProposedOption("a", "A", true, "why a"), ProposedOption("b", "B", false, "why b")),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )

    private val ids: Arbitrary<ChunkId> =
        Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(2).map { ChunkId(it) }

    @Provide
    fun citations(): Arbitrary<List<EvidenceCitation>> =
        ids.map { EvidenceCitation(it, "claim") }.list().ofMaxSize(12)

    /** Each fetch either succeeds (adds its chunk id) or fails or is denied (adds nothing). */
    @Provide
    fun fetches(): Arbitrary<List<ObservedCall>> {
        val succeeded = ids.map {
            ObservedCall(
                ToolResult.Succeeded(ToolName.FETCH_REFERENCE_CHUNK, ToolPayload.ReferenceChunkFetched(it)),
                ObservedToolBody.Chunk(it),
            )
        }
        val failed = Arbitraries.of(*FailureReason.values()).map {
            ObservedCall(ToolResult.Failed(ToolName.FETCH_REFERENCE_CHUNK, it), null)
        }
        val denied = Arbitraries.just(ObservedCall(ToolResult.Denied(ToolName.FETCH_REFERENCE_CHUNK), null))
        return Arbitraries.oneOf(succeeded, failed, denied).list().ofMaxSize(12)
    }

    private fun report(verdict: Verdict) = ReviewReport(
        listOf(Assessment(ReviewDimension.values().first(), verdict, "x", evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE)),
    )

    /**
     * Property 16: Citations are a subset of what was retrieved.
     * **Validates: Requirements 6.1, 6.2, 6.3, 6.4, 6.7**
     */
    @Property(tries = 200)
    fun `assembled citations are a subset of successfully fetched chunks with one finding per stripped citation`(
        @ForAll("fetches") fetches: List<ObservedCall>,
        @ForAll("citations") citations: List<EvidenceCitation>,
    ) {
        val review = ObservedCall(
            ToolResult.Succeeded(ToolName.REVIEW_QUESTION, ToolPayload.Opaque),
            ObservedToolBody.Review(QuestionDigest.of(original), ReviewOutcome.Reviewed(report(Verdict.FAIL))),
        )
        val revalidation = ObservedCall(
            ToolResult.Succeeded(ToolName.REVALIDATE_CORRECTED_QUESTION, ToolPayload.Opaque),
            ObservedToolBody.Revalidation(
                proposed,
                RevalidationResult(StructuralOutcome.Valid, report(Verdict.PASS), complete = true),
            ),
        )
        val assembled = ReportAssembler.assemble(
            ReportAssembler.Input(
                original = original,
                run = ObservedRun(listOf(review) + fetches + revalidation),
                maxAttempts = 3,
                proposalId = ProposalId("p-1"),
                agentChanges = listOf(QuestionChange("stem", "reworded", "clearer")),
                agentCitations = citations,
            ),
        )

        val fetched = fetches.map { it.result }
            .filterIsInstance<ToolResult.Succeeded>()
            .map { (it.payload as ToolPayload.ReferenceChunkFetched).chunkId }
            .toSet()
        val proposal = assertNotNull(assembled.proposal)
        val stripped = citations.count { it.chunkId !in fetched }

        assertTrue(proposal.citations.all { it.chunkId in fetched })
        assertEquals(citations.filter { it.chunkId in fetched }, proposal.citations)
        assertEquals(
            stripped,
            assembled.unresolvedFindings.count { it.reason == EvidenceLedger.UNSUPPORTED_CITATION && !it.resolved },
        )
    }
}
