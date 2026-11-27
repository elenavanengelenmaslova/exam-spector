package nl.vintik.examspector.agent.application.decision

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.Tag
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

/**
 * Feature: 02-investigative-review-and-repair
 * Property 18: A failed, denied or undecodable result is never REPAIRED.
 *
 * Starting from a run that would be REPAIRED, one defect is injected: a Failed or Denied call at any
 * position, or a succeeded call whose needed body is absent (undecodable). The verdict must then be
 * UNRESOLVED, whatever the flagging review verdict around it.
 *
 * **Validates: Requirements 9.1, 9.4, 9.6**
 */
@Tag("Property 18")
class FailureNeverRepairedProperty {
    private val original = QuestionUnderReview(
        stem = "Original?",
        options = listOf(QuestionOption("a", "A", true, "why a"), QuestionOption("b", "B", false, "why b")),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )
    private val digest = QuestionDigest.of(original)
    private val proposed = ProposedQuestion(
        stem = "Better?",
        options = listOf(ProposedOption("a", "A", true, "why a"), ProposedOption("b", "B", false, "why b")),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )

    private fun review(verdict: Verdict) = ObservedCall(
        ToolResult.Succeeded(ToolName.REVIEW_QUESTION, ToolPayload.Opaque),
        ObservedToolBody.Review(digest, ReviewOutcome.Reviewed(reportWith(verdict))),
    )

    private fun revalidation() = ObservedCall(
        ToolResult.Succeeded(ToolName.REVALIDATE_CORRECTED_QUESTION, ToolPayload.Opaque),
        ObservedToolBody.Revalidation(
            proposed,
            RevalidationResult(StructuralOutcome.Valid, reportWith(Verdict.PASS), complete = true),
        ),
    )

    private fun assemble(calls: List<ObservedCall>) = ReportAssembler.assemble(
        ReportAssembler.Input(
            original = original,
            run = ObservedRun(calls),
            maxAttempts = 3,
            proposalId = ProposalId("p-1"),
            agentChanges = listOf(QuestionChange("stem", "reworded", "clearer")),
        ),
    )

    @Provide
    fun badResults(): Arbitrary<ObservedCall> = Arbitraries.of(*ToolName.entries.toTypedArray()).flatMap { tool ->
        Arbitraries.oneOf(
            Arbitraries.of(*FailureReason.entries.toTypedArray())
                .map { ObservedCall(ToolResult.Failed(tool, it), null) },
            Arbitraries.just(ObservedCall(ToolResult.Denied(tool), null)),
        )
    }

    @Provide
    fun flaggingVerdict(): Arbitrary<Verdict> = Arbitraries.of(Verdict.FAIL, Verdict.CONCERNS)

    @Provide
    fun position(): Arbitrary<Int> = Arbitraries.integers().between(0, 2)

    @Property
    fun `a failed or denied call anywhere in the run is never repaired`(
        @ForAll("badResults") bad: ObservedCall,
        @ForAll("flaggingVerdict") verdict: Verdict,
        @ForAll("position") position: Int,
    ) {
        val calls = listOf(review(verdict), revalidation()).toMutableList().apply { add(position, bad) }

        assertEquals(RepairVerdict.UNRESOLVED, assemble(calls).verdict)
    }

    @Property
    fun `an undecodable review or revalidation is never repaired`(
        @ForAll("flaggingVerdict") verdict: Verdict,
        @ForAll dropReview: Boolean,
    ) {
        val undecodableReview = ObservedCall(ToolResult.Succeeded(ToolName.REVIEW_QUESTION, ToolPayload.Opaque), null)
        val undecodableRevalidation =
            ObservedCall(ToolResult.Succeeded(ToolName.REVALIDATE_CORRECTED_QUESTION, ToolPayload.Opaque), null)
        val calls = if (dropReview) {
            listOf(undecodableReview, revalidation())
        } else {
            listOf(review(verdict), undecodableRevalidation)
        }

        assertEquals(RepairVerdict.UNRESOLVED, assemble(calls).verdict)
    }

    @Property
    fun `the same run without the defect is repaired so the property is not vacuous`(
        @ForAll("flaggingVerdict") verdict: Verdict,
    ) {
        assertEquals(RepairVerdict.REPAIRED, assemble(listOf(review(verdict), revalidation())).verdict)
    }
}
