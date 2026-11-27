package nl.vintik.examspector.agent.application.decision

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.Tag
import nl.vintik.examspector.agent.domain.model.RepairProposal
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralIssue
import nl.vintik.examspector.agent.domain.model.StructuralIssueCode
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.domain.model.ReviewReport
import kotlin.test.assertEquals

@Tag("Property 15")
class OnlyFullyRevalidatedProposalsAdmittedProperty {
    private val structural: Arbitrary<StructuralOutcome> = Arbitraries.of(
        StructuralOutcome.Valid,
        StructuralOutcome.Invalid(listOf(StructuralIssue(StructuralIssueCode.STEM_BLANK, "m"))),
    )
    private val review: Arbitrary<ReviewReport?> = Arbitraries.of(ReviewReport(emptyList()), null)

    @Provide
    fun proposals(): Arbitrary<RepairProposal> {
        val absent = Arbitraries.just<RevalidationResult?>(null)
        val present = Combinators.combine(structural, review, Arbitraries.of(true, false))
            .`as` { s, r, c -> RevalidationResult(s, r, c) as RevalidationResult? }
        return Arbitraries.oneOf(absent, present)
            .map { sampleProposal(emptyList()).copy(revalidation = it) }
    }

    /**
     * Property 15: Only fully revalidated proposals are admitted.
     * **Validates: Requirements 5.8**
     */
    @Property(tries = 300)
    fun `admits is true iff revalidation exists, is complete, structurally valid and has a review`(
        @ForAll("proposals") p: RepairProposal,
    ) {
        val r = p.revalidation
        val expected = r != null && r.complete && r.structural is StructuralOutcome.Valid && r.review != null
        assertEquals(expected, RevalidationGate.admits(p))
    }
}
