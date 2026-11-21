package nl.vintik.examspector.agent.application.decision

import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralIssue
import nl.vintik.examspector.agent.domain.model.StructuralIssueCode
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.domain.model.ReviewReport
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RevalidationGateTest {
    private val invalid = StructuralOutcome.Invalid(listOf(StructuralIssue(StructuralIssueCode.STEM_BLANK, "m")))
    private val review = ReviewReport(emptyList())

    private fun admits(r: RevalidationResult?) =
        RevalidationGate.admits(sampleProposal(emptyList()).copy(revalidation = r))

    @Test
    fun `missing revalidation is rejected`() {
        assertFalse(admits(null))
    }

    @Test
    fun `incomplete revalidation is rejected`() {
        assertFalse(admits(RevalidationResult(StructuralOutcome.Valid, review, complete = false)))
    }

    @Test
    fun `structurally invalid revalidation is rejected`() {
        assertFalse(admits(RevalidationResult(invalid, review, complete = true)))
    }

    @Test
    fun `complete valid revalidation without a review is rejected`() {
        assertFalse(admits(RevalidationResult(StructuralOutcome.Valid, null, complete = true)))
    }

    @Test
    fun `complete valid revalidation with a review is admitted`() {
        assertTrue(admits(RevalidationResult(StructuralOutcome.Valid, review, complete = true)))
    }
}
