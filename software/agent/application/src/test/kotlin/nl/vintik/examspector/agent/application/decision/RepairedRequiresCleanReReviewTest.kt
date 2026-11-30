package nl.vintik.examspector.agent.application.decision

import nl.vintik.examspector.agent.domain.model.RepairProposal
import nl.vintik.examspector.agent.domain.model.RepairVerdict
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * F-008 path tests: REPAIRED means the proposal passed a full re-review. A re-review that ran to the end but
 * still calls for repair (the same rule `RepairDecision` applies to the original) is not a repair. Pure Kotlin,
 * no model, no AWS.
 */
class RepairedRequiresCleanReReviewTest {
    private val ok = ToolResult.Succeeded(ToolName.REVIEW_QUESTION, ToolPayload.Opaque)

    private fun proposalReReviewed(report: ReviewReport): RepairProposal =
        sampleProposal(emptyList()).copy(
            revalidation = RevalidationResult(StructuralOutcome.Valid, report, complete = true),
        )

    private fun verdictFor(reReview: ReviewReport) = FinalVerdictPolicy.decide(
        verdictInput(
            tools = listOf(ok),
            review = ReviewOutcome.Reviewed(reportWith(Verdict.FAIL)),
            proposal = proposalReReviewed(reReview),
        ),
    ).verdict

    @Test
    fun `every verdict that triggers repair in the re-review blocks REPAIRED`() {
        listOf(Verdict.FAIL, Verdict.CONCERNS, Verdict.TOO_EASY, Verdict.TOO_DIFFICULT).forEach { verdict ->
            assertEquals(RepairVerdict.UNRESOLVED, verdictFor(reportWith(verdict)), "re-review verdict $verdict")
        }
    }

    @Test
    fun `a clean re-review is still REPAIRED`() {
        listOf(Verdict.PASS, Verdict.APPROPRIATE).forEach { verdict ->
            assertEquals(RepairVerdict.REPAIRED, verdictFor(reportWith(verdict)), "re-review verdict $verdict")
        }
    }

    @Test
    fun `one remaining concern among passing dimensions is enough to block REPAIRED`() {
        val mixed = ReviewReport(
            reportWith(Verdict.PASS).assessments +
                reportWith(Verdict.CONCERNS).assessments.map { it.copy(dimension = nl.vintik.examspector.domain.model.ReviewDimension.CLARITY_AND_AMBIGUITY) },
        )
        assertEquals(RepairVerdict.UNRESOLVED, verdictFor(mixed))
    }

    @Test
    fun `an insufficient-basis re-review does not block REPAIRED, as it does not trigger repair of the original either`() {
        assertEquals(RepairVerdict.REPAIRED, verdictFor(reportWith(Verdict.INSUFFICIENT_BASIS)))
    }

    @Test
    fun `the original-only rule is unchanged - a clean original is REVIEW_ONLY whatever the proposal says`() {
        val verdict = FinalVerdictPolicy.decide(
            verdictInput(
                tools = listOf(ok),
                review = ReviewOutcome.Reviewed(reportWith(Verdict.PASS)),
                proposal = proposalReReviewed(reportWith(Verdict.FAIL)),
            ),
        ).verdict
        assertEquals(RepairVerdict.REVIEW_ONLY, verdict)
    }
}
