package nl.vintik.examspector.agent.application.decision

import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralIssue
import nl.vintik.examspector.agent.domain.model.StructuralIssueCode
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.Verdict
import nl.vintik.examspector.domain.rule.StructuralViolation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ObservedRunTest {

    private val original = QuestionUnderReview(
        stem = "Original?",
        options = listOf(QuestionOption("a", "A", true), QuestionOption("b", "B", false)),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )
    private val originalDigest = QuestionDigest.of(original)
    private val proposalDigest = QuestionDigest.of(sampleProposal(emptyList()).question)

    private fun ok(tool: ToolName, body: ObservedToolBody) =
        ObservedCall(ToolResult.Succeeded(tool, ToolPayload.Opaque), body)

    private fun review(digest: QuestionDigest, verdict: Verdict) =
        ok(ToolName.REVIEW_QUESTION, ObservedToolBody.Review(digest, ReviewOutcome.Reviewed(reportWith(verdict))))

    private fun structure(digest: QuestionDigest, outcome: StructuralOutcome) =
        ok(ToolName.VALIDATE_QUESTION_STRUCTURE, ObservedToolBody.Structure(digest, outcome))

    private val rejection = StructuralOutcome.Invalid(
        listOf(
            StructuralIssue(StructuralIssueCode.STEM_BLANK, "Stem must not be blank."),
            StructuralIssue(StructuralIssueCode.TOO_FEW_OPTIONS, "Too few."),
        ),
    )

    @Test
    fun `given a review of the original when asked then its review is the outcome`() {
        val run = ObservedRun(listOf(review(originalDigest, Verdict.PASS)))

        val outcome = run.reviewOutcomeFor(originalDigest)

        assertEquals(ReviewOutcome.Reviewed(reportWith(Verdict.PASS)), outcome)
    }

    @Test
    fun `given a review of a proposal only when asked for the original then there is no outcome`() {
        val run = ObservedRun(listOf(review(proposalDigest, Verdict.PASS)))

        assertNull(run.reviewOutcomeFor(originalDigest))
    }

    @Test
    fun `given reviews of a proposal and the original then only the original counts`() {
        val run = ObservedRun(
            listOf(review(proposalDigest, Verdict.CONCERNS), review(originalDigest, Verdict.PASS)),
        )

        assertEquals(ReviewOutcome.Reviewed(reportWith(Verdict.PASS)), run.reviewOutcomeFor(originalDigest))
    }

    @Test
    fun `given a structural rejection of the original then every violation is the outcome`() {
        val run = ObservedRun(listOf(structure(originalDigest, rejection)))

        val outcome = run.reviewOutcomeFor(originalDigest)

        assertEquals(
            ReviewOutcome.StructurallyRejected(
                listOf(
                    StructuralViolation(StructuralViolation.Code.STEM_BLANK, "Stem must not be blank."),
                    StructuralViolation(StructuralViolation.Code.TOO_FEW_OPTIONS, "Too few."),
                ),
            ),
            outcome,
        )
    }

    @Test
    fun `given a structural rejection of a proposal only then there is no outcome`() {
        val run = ObservedRun(listOf(structure(proposalDigest, rejection)))

        assertNull(run.reviewOutcomeFor(originalDigest))
    }

    @Test
    fun `given a valid structure result for the original then it is not a review outcome`() {
        val run = ObservedRun(listOf(structure(originalDigest, StructuralOutcome.Valid)))

        assertNull(run.reviewOutcomeFor(originalDigest))
    }

    @Test
    fun `given a failed review call then no outcome is taken`() {
        val run = ObservedRun(
            listOf(ObservedCall(ToolResult.Failed(ToolName.REVIEW_QUESTION, FailureReason.INTERNAL), null)),
        )

        assertNull(run.reviewOutcomeFor(originalDigest))
    }

    @Test
    fun `given revalidate calls then attempts counts every one including failed`() {
        val revalidation = ObservedToolBody.Revalidation(
            sampleProposal(emptyList()).question,
            RevalidationResult(StructuralOutcome.Valid, null, complete = false),
        )
        val run = ObservedRun(
            listOf(
                ok(ToolName.REVALIDATE_CORRECTED_QUESTION, revalidation),
                ObservedCall(ToolResult.Failed(ToolName.REVALIDATE_CORRECTED_QUESTION, FailureReason.TIMEOUT), null),
                review(originalDigest, Verdict.PASS),
            ),
        )

        assertEquals(2, run.attempts)
    }

    @Test
    fun `given chunk fetches then fetchedChunkIds lists distinct succeeded ids in order`() {
        val a = ChunkId("a")
        val b = ChunkId("b")
        val run = ObservedRun(
            listOf(
                ok(ToolName.FETCH_REFERENCE_CHUNK, ObservedToolBody.Chunk(b)),
                ObservedCall(ToolResult.Failed(ToolName.FETCH_REFERENCE_CHUNK, FailureReason.NOT_FOUND), null),
                ok(ToolName.FETCH_REFERENCE_CHUNK, ObservedToolBody.Chunk(a)),
                ok(ToolName.FETCH_REFERENCE_CHUNK, ObservedToolBody.Chunk(b)),
            ),
        )

        assertEquals(listOf(b, a), run.fetchedChunkIds)
    }

    @Test
    fun `given the calls then toolResults keep order`() {
        val calls = listOf(review(originalDigest, Verdict.PASS), structure(originalDigest, StructuralOutcome.Valid))

        assertEquals(calls.map { it.result }, ObservedRun(calls).toolResults)
    }

    @Test
    fun `given a body that does not belong to its tool then construction fails`() {
        assertFailsWith<IllegalArgumentException> {
            ObservedCall(
                ToolResult.Succeeded(ToolName.FETCH_REFERENCE_CHUNK, ToolPayload.Opaque),
                ObservedToolBody.Structure(originalDigest, StructuralOutcome.Valid),
            )
        }
    }

    @Test
    fun `given a body on a failed call then construction fails`() {
        assertFailsWith<IllegalArgumentException> {
            ObservedCall(
                ToolResult.Failed(ToolName.FETCH_REFERENCE_CHUNK, FailureReason.INTERNAL),
                ObservedToolBody.Chunk(ChunkId("a")),
            )
        }
    }
}
