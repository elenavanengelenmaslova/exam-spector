package nl.vintik.examspector.agent.application.decision

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.examspector.agent.domain.model.ProposalId
import nl.vintik.examspector.agent.domain.model.ProposedOption
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.Verdict
import kotlin.test.assertEquals

/**
 * Property 9: The diff is empty exactly when the proposal equals the original.
 *
 * **Validates: Requirements 3.7, 4.3, 4.5**
 *
 * Proposals are derived from the original by one of a small set of mutations (including none) so that
 * equal and unequal pairs both occur often. The oracle compares fields directly, independent of the
 * differ and of the digest.
 */
class QuestionDiffEmptyIffEqualProperty {

    data class Case(val original: QuestionUnderReview, val proposal: ProposedQuestion)

    private enum class Mutation { NONE, STEM, FORMAT, TEXT, CORRECT, EXPLANATION, ADD, REORDER, DUPLICATE_ID }

    private val words: Arbitrary<String> = Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(4)

    private val originals: Arbitrary<QuestionUnderReview> = Combinators.combine(
        words,
        Arbitraries.of(*QuestionFormat.values()),
        Arbitraries.integers().between(2, 4),
        words,
    ).`as` { stem, format, count, seed ->
        QuestionUnderReview(
            stem = stem,
            options = List(count) { QuestionOption("o$it", "$seed$it", it == 0, "why $seed$it") },
            format = format,
        )
    }

    @Provide
    fun cases(): Arbitrary<Case> = Combinators.combine(originals, Arbitraries.of(*Mutation.values()), words)
        .`as` { original, mutation, extra -> Case(original, mutate(original, mutation, extra)) }

    private fun mirror(original: QuestionUnderReview) = ProposedQuestion(
        stem = original.stem,
        options = original.options.map { ProposedOption(it.id, it.text, it.isCorrect, it.explanation!!) },
        format = original.format,
    )

    private fun mutate(original: QuestionUnderReview, mutation: Mutation, extra: String): ProposedQuestion {
        val base = mirror(original)
        val options = base.options
        val first = options.first()
        val last = options.last()
        return when (mutation) {
            Mutation.NONE -> base
            Mutation.STEM -> base.copy(stem = base.stem + extra)
            Mutation.FORMAT -> base.copy(format = QuestionFormat.values().first { it != base.format })
            Mutation.TEXT -> base.copy(options = listOf(first.copy(text = first.text + extra)) + options.drop(1))
            Mutation.CORRECT -> base.copy(options = listOf(first.copy(isCorrect = !first.isCorrect)) + options.drop(1))
            Mutation.EXPLANATION ->
                base.copy(options = options.dropLast(1) + last.copy(explanation = last.explanation + extra))
            Mutation.ADD -> base.copy(options = options + ProposedOption("n$extra", extra, false, "why $extra"))
            Mutation.REORDER -> base.copy(options = options.reversed())
            // The last option takes the first one's id; the differ must still see the change.
            Mutation.DUPLICATE_ID -> base.copy(options = options.dropLast(1) + last.copy(id = first.id))
        }
    }

    /** Direct field-by-field equality, written without the code under test. */
    private fun equal(original: QuestionUnderReview, proposal: ProposedQuestion): Boolean =
        original.stem == proposal.stem &&
            original.format == proposal.format &&
            original.options.size == proposal.options.size &&
            original.options.zip(proposal.options).all { (o, p) ->
                o.id == p.id && o.text == p.text && o.isCorrect == p.isCorrect && o.explanation == p.explanation
            }

    @Property(tries = 300)
    fun `the diff is empty if and only if the proposal equals the original`(@ForAll("cases") case: Case) {
        val diff = QuestionDiffer.diff(case.original, case.proposal)

        assertEquals(equal(case.original, case.proposal), diff.changes.isEmpty())
    }

    /** An empty agent change list with a non-empty diff yields exactly one incomplete-change-list finding. */
    @Property(tries = 200)
    fun `an empty change list with a non-empty diff yields exactly one incomplete change list finding`(
        @ForAll("cases") case: Case,
    ) {
        val diffEmpty = QuestionDiffer.diff(case.original, case.proposal).changes.isEmpty()
        val calls = listOf(
            ObservedCall(
                ToolResult.Succeeded(ToolName.REVIEW_QUESTION, ToolPayload.Opaque),
                ObservedToolBody.Review(
                    QuestionDigest.of(case.original),
                    ReviewOutcome.Reviewed(reportWith(Verdict.FAIL)),
                ),
            ),
            ObservedCall(
                ToolResult.Succeeded(ToolName.REVALIDATE_CORRECTED_QUESTION, ToolPayload.Opaque),
                ObservedToolBody.Revalidation(
                    case.proposal,
                    RevalidationResult(StructuralOutcome.Valid, reportWith(Verdict.PASS), complete = true),
                ),
            ),
        )

        val report = ReportAssembler.assemble(
            ReportAssembler.Input(
                original = case.original,
                run = ObservedRun(calls),
                maxAttempts = 3,
                proposalId = ProposalId("p-1"),
                agentChanges = emptyList(),
            ),
        )

        val incomplete = report.unresolvedFindings.count { it.reason == ReportAssembler.INCOMPLETE_CHANGE_LIST }
        assertEquals(if (diffEmpty) 0 else 1, incomplete)
    }
}
