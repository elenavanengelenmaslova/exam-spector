package nl.vintik.examspector.agent.application.decision

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.examspector.agent.domain.model.RepairProposal
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralIssue
import nl.vintik.examspector.agent.domain.model.StructuralIssueCode
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.domain.model.ReviewReport
import kotlin.test.assertFalse

class RevalidationGateProperty {
    private val structural: Arbitrary<StructuralOutcome> = Arbitraries.of(
        StructuralOutcome.Valid,
        StructuralOutcome.Invalid(listOf(StructuralIssue(StructuralIssueCode.STEM_BLANK, "m"))),
    )
    private val review: Arbitrary<ReviewReport?> = Arbitraries.of(ReviewReport(emptyList()), null)

    @Provide
    fun missingOrIncomplete(): Arbitrary<RepairProposal> {
        val missing = Arbitraries.just<RevalidationResult?>(null)
        val incomplete = Combinators.combine(structural, review)
            .`as` { s, r -> RevalidationResult(s, r, complete = false) as RevalidationResult? }
        return Arbitraries.oneOf(missing, incomplete)
            .map { sampleProposal(emptyList()).copy(revalidation = it) }
    }

    /**
     * Property 3: Missing or incomplete revalidation is rejected.
     * **Validates: Requirements 5.5**
     */
    @Property(tries = 200)
    fun `missing or incomplete revalidation is always rejected`(@ForAll("missingOrIncomplete") p: RepairProposal) {
        assertFalse(RevalidationGate.admits(p))
    }
}
