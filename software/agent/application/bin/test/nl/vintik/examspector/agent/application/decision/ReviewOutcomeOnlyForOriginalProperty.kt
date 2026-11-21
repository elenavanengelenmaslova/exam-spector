package nl.vintik.examspector.agent.application.decision

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.Tag
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.Verdict
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Property 5: The Review_Outcome is accepted only for the original.
 *
 * The observed review becomes the Review_Outcome if and only if the reviewed question equals the original,
 * and the digest of equal questions is equal.
 */
@Tag("Property 5")
class ReviewOutcomeOnlyForOriginalProperty {

    // A tiny alphabet makes independently drawn questions collide often enough to exercise the equal branch.
    @Provide
    fun questions(): Arbitrary<QuestionUnderReview> {
        val text = Arbitraries.strings().withCharRange('a', 'b').ofMinLength(1).ofMaxLength(1)
        val options = text.list().ofMinSize(2).ofMaxSize(2).map { texts ->
            texts.mapIndexed { i, t -> QuestionOption("o$i", t, i == 0) }
        }
        return Combinators.combine(text, options).`as` { stem, opts ->
            QuestionUnderReview(stem = stem, options = opts, format = QuestionFormat.MULTIPLE_CHOICE)
        }
    }

    private fun reviewed(question: QuestionUnderReview) = ObservedRun(
        listOf(
            ObservedCall(
                ToolResult.Succeeded(ToolName.REVIEW_QUESTION, ToolPayload.Opaque),
                ObservedToolBody.Review(
                    QuestionDigest.of(question),
                    ReviewOutcome.Reviewed(reportWith(Verdict.PASS)),
                ),
            ),
        ),
    )

    /** **Validates: Requirements 2.2, 2.3, 2.4, 2.5** */
    @Property(tries = 300)
    fun `the observed review is the outcome iff the reviewed question equals the original`(
        @ForAll("questions") original: QuestionUnderReview,
        @ForAll("questions") reviewedQuestion: QuestionUnderReview,
    ) {
        val outcome = reviewed(reviewedQuestion).reviewOutcomeFor(QuestionDigest.of(original))

        if (original == reviewedQuestion) {
            assertEquals(ReviewOutcome.Reviewed(reportWith(Verdict.PASS)), outcome)
        } else {
            assertNull(outcome)
        }
    }

    /** **Validates: Requirements 2.2, 2.3** */
    @Property(tries = 200)
    fun `equal questions have equal digests and an equal copy is always accepted`(
        @ForAll("questions") original: QuestionUnderReview,
    ) {
        val copy = original.copy()

        assertEquals(QuestionDigest.of(original), QuestionDigest.of(copy))
        assertEquals(
            ReviewOutcome.Reviewed(reportWith(Verdict.PASS)),
            reviewed(copy).reviewOutcomeFor(QuestionDigest.of(original)),
        )
    }
}
