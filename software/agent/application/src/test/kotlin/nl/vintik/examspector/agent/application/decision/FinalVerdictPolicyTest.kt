package nl.vintik.examspector.agent.application.decision

import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.Finding
import nl.vintik.examspector.agent.domain.model.RepairProposal
import nl.vintik.examspector.agent.domain.model.RepairVerdict
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralIssue
import nl.vintik.examspector.agent.domain.model.StructuralIssueCode
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

internal fun reportWith(verdict: Verdict) = ReviewReport(
    listOf(
        Assessment(
            dimension = ReviewDimension.FACTUAL_CORRECTNESS,
            verdict = verdict,
            explanation = "x",
            evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE,
        ),
    ),
)

/** An original that differs from [sampleProposal]'s question, so the identical-proposal rule does not fire. */
internal val differentOriginal = QuestionUnderReview(
    stem = "Old stem?",
    options = listOf(QuestionOption("a", "A", true), QuestionOption("b", "B", false)),
    format = QuestionFormat.MULTIPLE_CHOICE,
)

/** An original equal, field for field, to [sampleProposal]'s question. */
internal val identicalOriginal = QuestionUnderReview(
    stem = "Which?",
    options = listOf(QuestionOption("a", "A", true, "why"), QuestionOption("b", "B", false, "why not")),
    format = QuestionFormat.MULTIPLE_CHOICE,
)

internal fun verdictInput(
    tools: List<ToolResult>,
    review: ReviewOutcome?,
    proposal: RepairProposal?,
    findings: List<Finding> = emptyList(),
    original: QuestionUnderReview = differentOriginal,
    attemptsMade: Int = 0,
    maxAttempts: Int = 3,
) = VerdictInput(tools, review, proposal, findings, original, attemptsMade, maxAttempts)

class FinalVerdictPolicyTest {
    private val ok = ToolResult.Succeeded(ToolName.REVIEW_QUESTION, ToolPayload.Opaque)
    private val failed = ToolResult.Failed(ToolName.REVALIDATE_CORRECTED_QUESTION, FailureReason.INTERNAL)
    private val denied = ToolResult.Denied(ToolName.FETCH_REFERENCE_CHUNK)

    private fun proposal(structural: StructuralOutcome?, complete: Boolean = true, withReview: Boolean = true) =
        sampleProposal(emptyList()).copy(
            revalidation = structural?.let {
                RevalidationResult(it, if (withReview) reportWith(Verdict.PASS) else null, complete)
            },
        )

    private val invalid = StructuralOutcome.Invalid(listOf(StructuralIssue(StructuralIssueCode.STEM_BLANK, "m")))

    /** Expected verdict, written independently of the policy implementation. */
    private fun expected(
        toolFailure: Boolean,
        review: ReviewOutcome?,
        proposal: RepairProposal?,
    ): RepairVerdict = when {
        toolFailure -> RepairVerdict.UNRESOLVED
        review !is ReviewOutcome.Reviewed -> RepairVerdict.UNRESOLVED
        review.report.assessments.none { it.verdict == Verdict.FAIL } -> RepairVerdict.REVIEW_ONLY
        proposal?.revalidation?.structural == StructuralOutcome.Valid &&
            proposal.revalidation?.complete == true && proposal.revalidation?.review != null -> RepairVerdict.REPAIRED
        else -> RepairVerdict.UNRESOLVED
    }

    @Test
    fun `exhaustive structural x review x tool failure`() {
        val reviews: List<ReviewOutcome?> = listOf(
            null,
            ReviewOutcome.StructurallyRejected(emptyList()),
            ReviewOutcome.Reviewed(reportWith(Verdict.PASS)),
            ReviewOutcome.Reviewed(reportWith(Verdict.FAIL)),
        )
        val proposals: List<RepairProposal?> = listOf(
            null,
            proposal(null),
            proposal(StructuralOutcome.Valid),
            proposal(StructuralOutcome.Valid, complete = false),
            proposal(StructuralOutcome.Valid, withReview = false),
            proposal(invalid),
        )
        val toolSets: List<List<ToolResult>> = listOf(listOf(ok), listOf(ok, failed), listOf(ok, denied))

        var combos = 0
        for (review in reviews) for (p in proposals) for (tools in toolSets) {
            val failure = tools.any { it !is ToolResult.Succeeded }
            val outcome = FinalVerdictPolicy.decide(verdictInput(tools, review, p))
            assertEquals(expected(failure, review, p), outcome.verdict, "review=$review proposal=$p tools=$tools")
            combos++
        }
        assertEquals(4 * 6 * 3, combos)
    }

    @Test
    fun `tool failure never yields REPAIRED even with a perfect proposal`() {
        val perfect = proposal(StructuralOutcome.Valid)
        val review = ReviewOutcome.Reviewed(reportWith(Verdict.FAIL))
        for (bad in listOf(failed, denied)) {
            val outcome = FinalVerdictPolicy.decide(
                verdictInput(listOf(ok, bad), review, perfect),
            )
            assertEquals(RepairVerdict.UNRESOLVED, outcome.verdict)
        }
        assertEquals(
            RepairVerdict.REPAIRED,
            FinalVerdictPolicy.decide(verdictInput(listOf(ok), review, perfect)).verdict,
        )
    }

    @Test
    fun `a tool failure beats review-only`() {
        val outcome = FinalVerdictPolicy.decide(
            verdictInput(listOf(failed), ReviewOutcome.Reviewed(reportWith(Verdict.PASS)), null),
        )
        assertNotEquals(RepairVerdict.REVIEW_ONLY, outcome.verdict)
    }

    @Test
    fun `unresolved outcome carries every unresolved finding and no resolved one`() {
        val open1 = Finding(ReviewDimension.FACTUAL_CORRECTNESS, "a", resolved = false, reason = "r")
        val open2 = Finding(null, "b", resolved = false, reason = "r")
        val done = Finding(null, "c", resolved = true, reason = "r")
        val outcome = FinalVerdictPolicy.decide(
            verdictInput(listOf(failed), null, null, findings = listOf(open1, done, open2)),
        )
        assertEquals(RepairVerdict.UNRESOLVED, outcome.verdict)
        assertEquals(listOf(open1, open2), outcome.unresolvedFindings)
    }

    private val failingReview = ReviewOutcome.Reviewed(reportWith(Verdict.FAIL))
    private val passingReview = ReviewOutcome.Reviewed(reportWith(Verdict.PASS))

    @Test
    fun `a proposal identical to the original is never REPAIRED`() {
        val outcome = FinalVerdictPolicy.decide(
            verdictInput(listOf(ok), failingReview, proposal(StructuralOutcome.Valid), original = identicalOriginal),
        )
        assertEquals(RepairVerdict.UNRESOLVED, outcome.verdict)
    }

    @Test
    fun `a proposal differing in one field is not treated as identical`() {
        val changedStem = identicalOriginal.copy(stem = "Which one?")
        val changedFlag = identicalOriginal.copy(
            options = identicalOriginal.options.mapIndexed { i, o -> if (i == 0) o.copy(isCorrect = false) else o },
        )
        val reordered = identicalOriginal.copy(options = identicalOriginal.options.reversed())
        for (original in listOf(changedStem, changedFlag, reordered)) {
            val outcome = FinalVerdictPolicy.decide(
                verdictInput(listOf(ok), failingReview, proposal(StructuralOutcome.Valid), original = original),
            )
            assertEquals(RepairVerdict.REPAIRED, outcome.verdict, "original=$original")
        }
    }

    @Test
    fun `attempts above the budget are UNRESOLVED, attempts at the budget are not`() {
        val perfect = proposal(StructuralOutcome.Valid)
        assertEquals(
            RepairVerdict.UNRESOLVED,
            FinalVerdictPolicy.decide(
                verdictInput(listOf(ok), failingReview, perfect, attemptsMade = 4, maxAttempts = 3),
            ).verdict,
        )
        assertEquals(
            RepairVerdict.REPAIRED,
            FinalVerdictPolicy.decide(
                verdictInput(listOf(ok), failingReview, perfect, attemptsMade = 3, maxAttempts = 3),
            ).verdict,
        )
    }

    @Test
    fun `over budget also overrides review-only`() {
        val outcome = FinalVerdictPolicy.decide(
            verdictInput(listOf(ok), passingReview, null, attemptsMade = 2, maxAttempts = 1),
        )
        assertEquals(RepairVerdict.UNRESOLVED, outcome.verdict)
    }

    @Test
    fun `rule order - tool failure is decided first and findings are still returned`() {
        val open = Finding(null, "x", resolved = false, reason = "r")
        val outcome = FinalVerdictPolicy.decide(
            verdictInput(
                listOf(ok, failed), failingReview, proposal(StructuralOutcome.Valid),
                findings = listOf(open), original = identicalOriginal, attemptsMade = 9, maxAttempts = 1,
            ),
        )
        assertEquals(RepairVerdict.UNRESOLVED, outcome.verdict)
        assertEquals(listOf(open), outcome.unresolvedFindings)
    }

    @Test
    fun `rule order - no repair needed is decided before any proposal is looked at (F-033)`() {
        // Before F-033 an identical proposal beat REVIEW_ONLY, so a clean question ended UNRESOLVED (CQ-41).
        val identical = FinalVerdictPolicy.decide(
            verdictInput(listOf(ok), passingReview, proposal(StructuralOutcome.Valid), original = identicalOriginal),
        )
        assertEquals(RepairVerdict.REVIEW_ONLY, identical.verdict)
        val noProposalPass = FinalVerdictPolicy.decide(verdictInput(listOf(ok), passingReview, null))
        assertEquals(RepairVerdict.REVIEW_ONLY, noProposalPass.verdict)
        // With a review that needs repair, an identical proposal is still never REPAIRED.
        val identicalAfterFail = FinalVerdictPolicy.decide(
            verdictInput(listOf(ok), failingReview, proposal(StructuralOutcome.Valid), original = identicalOriginal),
        )
        assertEquals(RepairVerdict.UNRESOLVED, identicalAfterFail.verdict)
    }

    /** The F-032 shape: the key moves from b to a, a chunk was supplied, and nothing was fetched. */
    private val keyMovedOriginal = QuestionUnderReview(
        stem = "Old stem?",
        options = listOf(QuestionOption("a", "A", false), QuestionOption("b", "B", true)),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )
    private val supplied = setOf(ChunkId("chunk-lambda"))
    private fun fetched(id: String) =
        ToolResult.Succeeded(ToolName.FETCH_REFERENCE_CHUNK, ToolPayload.ReferenceChunkFetched(ChunkId(id)))

    @Test
    fun `a key change with supplied chunks and no fetch is never REPAIRED (F-032)`() {
        val input = verdictInput(listOf(ok), failingReview, proposal(StructuralOutcome.Valid), original = keyMovedOriginal)
            .copy(suppliedChunkIds = supplied)
        assertEquals(RepairVerdict.UNRESOLVED, FinalVerdictPolicy.decide(input).verdict)
    }

    @Test
    fun `the same key change is REPAIRED once a supplied chunk was fetched (F-032)`() {
        val input = verdictInput(listOf(ok, fetched("chunk-lambda")), failingReview, proposal(StructuralOutcome.Valid), original = keyMovedOriginal)
            .copy(suppliedChunkIds = supplied)
        assertEquals(RepairVerdict.REPAIRED, FinalVerdictPolicy.decide(input).verdict)
    }

    @Test
    fun `the F-032 rule needs all three conditions - supplied chunks, a key change, no fetch`() {
        val unchangedKey = verdictInput(listOf(ok), failingReview, proposal(StructuralOutcome.Valid), original = differentOriginal)
            .copy(suppliedChunkIds = supplied)
        assertEquals(RepairVerdict.REPAIRED, FinalVerdictPolicy.decide(unchangedKey).verdict, "key unchanged")
        val noChunks = verdictInput(listOf(ok), failingReview, proposal(StructuralOutcome.Valid), original = keyMovedOriginal)
        assertEquals(RepairVerdict.REPAIRED, FinalVerdictPolicy.decide(noChunks).verdict, "no chunks supplied")
        val foreignFetch = verdictInput(listOf(ok, fetched("chunk-other")), failingReview, proposal(StructuralOutcome.Valid), original = keyMovedOriginal)
            .copy(suppliedChunkIds = supplied)
        assertEquals(RepairVerdict.UNRESOLVED, FinalVerdictPolicy.decide(foreignFetch).verdict, "only a supplied chunk counts")
    }
}
