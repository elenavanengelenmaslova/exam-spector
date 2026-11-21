package nl.vintik.examspector.agent.application.decision

import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Tag
import net.jqwik.api.constraints.IntRange
import nl.vintik.examspector.agent.domain.model.ProposalId
import nl.vintik.examspector.agent.domain.model.ProposedOption
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.QuestionChange
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.agent.domain.model.RepairVerdict
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.Verdict
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/**
 * Property 14: The repair budget is never exceeded.
 *
 * For any limit 0..10 and any number of observed revalidate calls, the admitted count is
 * `min(calls, limit)`, limit 0 admits none, and the first call beyond the limit yields one budget
 * finding and UNRESOLVED.
 *
 * **Validates: Requirements 5.3, 5.4, 5.5, 5.6, 5.7, 15.1, 15.3, 15.4, 15.5**
 */
@Tag("Property 14")
class RepairBudgetNeverExceededProperty {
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

    private fun review() = ObservedCall(
        ToolResult.Succeeded(ToolName.REVIEW_QUESTION, ToolPayload.Opaque),
        ObservedToolBody.Review(QuestionDigest.of(original), ReviewOutcome.Reviewed(reportWith(Verdict.FAIL))),
    )

    private fun revalidate() = ObservedCall(
        ToolResult.Succeeded(ToolName.REVALIDATE_CORRECTED_QUESTION, ToolPayload.Opaque),
        ObservedToolBody.Revalidation(
            proposed,
            RevalidationResult(StructuralOutcome.Valid, reportWith(Verdict.PASS), complete = true),
        ),
    )

    private fun assemble(limit: Int, calls: Int) = ReportAssembler.assemble(
        ReportAssembler.Input(
            original = original,
            run = ObservedRun(listOf(review()) + List(calls) { revalidate() }),
            maxAttempts = limit,
            proposalId = ProposalId("p-1"),
            agentChanges = listOf(QuestionChange("stem", "reworded", "clearer")),
        ),
    )

    @Property(tries = 200)
    fun `admitted attempts are min of calls and limit`(
        @ForAll @IntRange(min = 0, max = 10) limit: Int,
        @ForAll @IntRange(min = 0, max = 15) calls: Int,
    ) {
        assertEquals(minOf(calls, limit), assemble(limit, calls).attempts)
    }

    @Property(tries = 100)
    fun `limit zero admits none and never carries a proposal`(
        @ForAll @IntRange(min = 1, max = 15) calls: Int,
    ) {
        val report = assemble(0, calls)

        assertEquals(0, report.attempts)
        assertNull(report.proposal)
        assertEquals(RepairVerdict.UNRESOLVED, report.verdict)
    }

    @Property(tries = 200)
    fun `the first call beyond the limit yields one budget finding and unresolved`(
        @ForAll @IntRange(min = 0, max = 10) limit: Int,
        @ForAll @IntRange(min = 1, max = 5) extra: Int,
    ) {
        val report = assemble(limit, limit + extra)

        assertEquals(RepairVerdict.UNRESOLVED, report.verdict)
        assertEquals(1, report.unresolvedFindings.count { it.reason == ReportAssembler.BUDGET_EXHAUSTED })
    }

    @Property(tries = 200)
    fun `calls within the limit never record a budget finding`(
        @ForAll @IntRange(min = 1, max = 10) limit: Int,
        @ForAll @IntRange(min = 1, max = 10) calls: Int,
    ) {
        if (calls > limit) return
        val report = assemble(limit, calls)

        assertEquals(0, report.unresolvedFindings.count { it.reason == ReportAssembler.BUDGET_EXHAUSTED })
        assertNotEquals(RepairVerdict.UNRESOLVED, report.verdict)
    }
}
