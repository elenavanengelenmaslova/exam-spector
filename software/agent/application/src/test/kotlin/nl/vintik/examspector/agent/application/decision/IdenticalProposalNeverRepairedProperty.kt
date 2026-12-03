package nl.vintik.examspector.agent.application.decision

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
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
import kotlin.test.assertNotEquals

/**
 * Property 12: An identical proposal is never REPAIRED.
 *
 * For any original, a Latest_Proposal equal to it yields a verdict other than `REPAIRED`, whatever the
 * agent's change list or the attempt count. When the review needed a repair the verdict is `UNRESOLVED`
 * with exactly one identical-proposal finding; when the review passed it is `REVIEW_ONLY` with none
 * (F-033: the review-only rule now runs before the identical-proposal rule).
 *
 * **Validates: Requirements 4.5, 4.6**
 */
@Tag("Property 12")
class IdenticalProposalNeverRepairedProperty {

    data class Case(
        val original: QuestionUnderReview,
        val reviewVerdict: Verdict,
        val changes: List<QuestionChange>,
        val revalidations: Int,
        val maxAttempts: Int,
    )

    private val words: Arbitrary<String> = Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(5)

    private val originals: Arbitrary<QuestionUnderReview> = Combinators.combine(
        words,
        Arbitraries.of(*QuestionFormat.values()),
        Arbitraries.integers().between(2, 5),
        words,
    ).`as` { stem, format, count, seed ->
        QuestionUnderReview(
            stem = stem,
            options = List(count) { QuestionOption("o$it", "$seed$it", it == 0, "why $seed$it") },
            format = format,
        )
    }

    private val changeLists: Arbitrary<List<QuestionChange>> =
        words.map { QuestionChange("stem", it, it) }.list().ofMinSize(0).ofMaxSize(3)

    @Provide
    fun cases(): Arbitrary<Case> = Combinators.combine(
        originals,
        Arbitraries.of(Verdict.PASS, Verdict.FAIL),
        changeLists,
        Arbitraries.integers().between(1, 3),
    ).`as` { original, verdict, changes, revalidations ->
        // The budget always admits every revalidation, so the budget rule never masks the identical rule.
        Case(original, verdict, changes, revalidations, maxAttempts = revalidations)
    }

    private fun mirror(original: QuestionUnderReview) = ProposedQuestion(
        stem = original.stem,
        options = original.options.map { ProposedOption(it.id, it.text, it.isCorrect, it.explanation!!) },
        format = original.format,
    )

    private fun assemble(case: Case) = ReportAssembler.assemble(
        ReportAssembler.Input(
            original = case.original,
            run = ObservedRun(
                listOf(
                    ObservedCall(
                        ToolResult.Succeeded(ToolName.REVIEW_QUESTION, ToolPayload.Opaque),
                        ObservedToolBody.Review(
                            QuestionDigest.of(case.original),
                            ReviewOutcome.Reviewed(reportWith(case.reviewVerdict)),
                        ),
                    ),
                ) + List(case.revalidations) {
                    ObservedCall(
                        ToolResult.Succeeded(ToolName.REVALIDATE_CORRECTED_QUESTION, ToolPayload.Opaque),
                        ObservedToolBody.Revalidation(
                            mirror(case.original),
                            RevalidationResult(StructuralOutcome.Valid, reportWith(Verdict.PASS), complete = true),
                        ),
                    )
                },
            ),
            maxAttempts = case.maxAttempts,
            proposalId = ProposalId("p-1"),
            agentChanges = case.changes,
        ),
    )

    @Property(tries = 300)
    fun `an identical proposal is never repaired and yields exactly one identical proposal finding`(
        @ForAll("cases") case: Case,
    ) {
        val report = assemble(case)

        assertNotEquals(RepairVerdict.REPAIRED, report.verdict)
        if (case.reviewVerdict == Verdict.PASS) {
            // F-033: a review that found nothing to repair is REVIEW_ONLY, and an agent's unneeded
            // identical proposal does not turn it into an unresolved repair.
            assertEquals(RepairVerdict.REVIEW_ONLY, report.verdict)
            assertEquals(0, report.unresolvedFindings.count { it.reason == ReportAssembler.IDENTICAL_PROPOSAL })
        } else {
            assertEquals(RepairVerdict.UNRESOLVED, report.verdict)
            assertEquals(1, report.unresolvedFindings.count { it.reason == ReportAssembler.IDENTICAL_PROPOSAL })
        }
    }
}
