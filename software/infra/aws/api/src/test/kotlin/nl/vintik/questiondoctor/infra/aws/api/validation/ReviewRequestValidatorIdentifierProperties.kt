package nl.vintik.questiondoctor.infra.aws.api.validation

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.questiondoctor.infra.aws.api.dto.AnswerOptionDto
import nl.vintik.questiondoctor.infra.aws.api.dto.QuestionFormatDto
import nl.vintik.questiondoctor.infra.aws.api.dto.ReviewRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Property tests for answer-option identifier uniqueness in [ReviewRequestValidator] (design Property 2).
 *
 * Property 2: Answer-option identifiers must be unique after trim, compared case-sensitively.
 * For any set of options where two or more ids are equal after trimming (same case), the validator
 * returns [ValidationResult.Invalid] naming the duplicated identifier; for any set whose trimmed ids
 * are all distinct — including ids that differ only by letter case (e.g. `"a"` vs `"A"`) — the
 * uniqueness check passes.
 *
 * Every other field is held valid so only the uniqueness rule is exercised: a `SINGLE_ANSWER` question
 * with a non-blank stem, exactly one correct option, in-bounds option text, and no exam context. The
 * validator runs the id checks (present → length → uniqueness) before option text and correct-count,
 * so a uniqueness violation is reported before any other rule can fire.
 *
 * Pure validation only — no Bedrock calls (see testing-and-evals steering).
 *
 * Validates: Requirements 4.5
 */
class ReviewRequestValidatorIdentifierProperties {

    /**
     * Rejection half: a set in which two options share an identifier after trimming (same case) is
     * rejected, and the message surfaces the duplicated (trimmed) identifier.
     */
    @Property(tries = 200)
    fun `options sharing an identifier after trim are rejected and the duplicate id is named`(
        @ForAll("distinctTrimmedIds") distinctIds: List<String>,
        @ForAll("whitespacePadding") leftPad: String,
        @ForAll("whitespacePadding") rightPad: String,
    ) {
        // Duplicate the first id: a second option carries the same trimmed id (same case), differing
        // only by surrounding whitespace to prove the comparison is after-trim, not raw-string.
        val duplicatedId = distinctIds.first()
        val ids = distinctIds + "$leftPad$duplicatedId$rightPad"

        val result = ReviewRequestValidator.validate(singleAnswerRequest(ids))

        assertTrue(
            result is ValidationResult.Invalid,
            "ids with a post-trim collision on '$duplicatedId' must be rejected, got $result",
        )
        val message = (result as ValidationResult.Invalid).message
        assertEquals(
            "Duplicate answer option identifier: '$duplicatedId'.",
            message,
            "the rejection must name the duplicated trimmed identifier",
        )
    }

    /**
     * Acceptance half: a set whose trimmed ids are all distinct passes validation — the uniqueness
     * check never fires. Distinctness is case-sensitive, so ids differing only by case are distinct.
     */
    @Property(tries = 200)
    fun `options with distinct trimmed ids pass validation`(
        @ForAll("distinctTrimmedIds") ids: List<String>,
    ) {
        val result = ReviewRequestValidator.validate(singleAnswerRequest(ids))

        assertTrue(
            result is ValidationResult.Valid,
            "distinct trimmed ids must not trip the uniqueness rule (or any other), got $result",
        )
    }

    /**
     * Case-sensitivity: ids differing only by letter case are distinct, so a question whose only
     * near-collision is case ("a" vs "A") is accepted rather than flagged as a duplicate.
     */
    @Property(tries = 100)
    fun `ids differing only by letter case are treated as distinct`(
        @ForAll("caseFlippablePair") pair: Pair<String, String>,
    ) {
        val (lower, upper) = pair
        val result = ReviewRequestValidator.validate(singleAnswerRequest(listOf(lower, upper)))

        assertTrue(
            result is ValidationResult.Valid,
            "case-only differences ('$lower' vs '$upper') are distinct and must be accepted, got $result",
        )
    }

    /**
     * Builds an otherwise-valid `SINGLE_ANSWER` request from a list of option identifiers: exactly one
     * correct option, non-blank in-bounds stem and option text, no exam context. Only the identifiers
     * vary, so any `Invalid` result is attributable to the uniqueness (or id-shape) rule under test.
     */
    private fun singleAnswerRequest(ids: List<String>): ReviewRequest {
        val options = ids.mapIndexed { index, id ->
            AnswerOptionDto(
                id = id,
                text = "Option text $index",
                isCorrect = index == 0,
                explanation = null,
            )
        }
        return ReviewRequest(
            stem = "A valid question stem.",
            options = options,
            format = QuestionFormatDto.SINGLE_ANSWER.name,
            examContext = null,
        )
    }

    /**
     * A list of 2..9 identifiers that are distinct after trim (case-sensitive), each non-blank and
     * within the 64-char bound. Headroom of one is left below the 10-option maximum so the rejection
     * generator can append a duplicate and still respect the 2..10 option-count rule.
     *
     * Ids are drawn from a mixed-case alphanumeric alphabet so case-only variants can occur naturally,
     * and uniqueness is enforced on the raw value, which here carries no surrounding whitespace, so
     * raw-distinct implies trim-distinct.
     */
    @Provide
    fun distinctTrimmedIds(): Arbitrary<List<String>> =
        safeId().list().ofMinSize(2).ofMaxSize(9).uniqueElements()

    /** A single non-blank identifier of 1..64 chars from a mixed-case alphanumeric alphabet. */
    private fun safeId(): Arbitrary<String> =
        Arbitraries.strings()
            .withCharRange('a', 'z')
            .withCharRange('A', 'Z')
            .withCharRange('0', '9')
            .ofMinLength(1)
            .ofMaxLength(64)

    /** Whitespace used to pad a duplicated id so the collision is only visible after trimming. */
    @Provide
    fun whitespacePadding(): Arbitrary<String> =
        Arbitraries.of(" ", "  ", "\t", "\n", " \t ", "")

    /**
     * A pair of ids that are equal ignoring case but differ in case (so they are case-sensitively
     * distinct): a lower-case id and the same id upper-cased, requiring at least one letter so the
     * case flip actually changes the string.
     */
    @Provide
    fun caseFlippablePair(): Arbitrary<Pair<String, String>> {
        val letterHeavy: Arbitrary<String> = Arbitraries.strings()
            .withCharRange('a', 'z')
            .ofMinLength(1)
            .ofMaxLength(32)
        return letterHeavy.map { lower -> lower to lower.uppercase() }
    }
}
