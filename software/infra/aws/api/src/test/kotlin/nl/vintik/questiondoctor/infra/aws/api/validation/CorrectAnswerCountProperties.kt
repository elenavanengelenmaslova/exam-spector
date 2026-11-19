package nl.vintik.questiondoctor.infra.aws.api.validation

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.questiondoctor.infra.aws.api.dto.AnswerOptionDto
import nl.vintik.questiondoctor.infra.aws.api.dto.QuestionFormatDto
import nl.vintik.questiondoctor.infra.aws.api.dto.ReviewRequest
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Property test for [ReviewRequestValidator] — design Property 4: the correct-answer count is enforced
 * per format.
 *
 * For any request whose format is recognised and whose every other field is within bounds, the
 * correct-answer count is accepted exactly when the format is `SINGLE_ANSWER` with exactly one correct
 * option, or `MULTIPLE_ANSWER` with between two and three correct options inclusive. Every other
 * correct-count is rejected with a [ValidationResult.Invalid] whose message states the per-format rule.
 *
 * Every field other than the correctness flags is kept deliberately valid (non-blank stem, 2..10
 * unique option ids, valid option text, no exam context) so only the per-format correct-count rule can
 * fire. The generators cover the boundaries directly: SINGLE with 0, 1, and 2+ correct; MULTIPLE with
 * 0, 1, 2, 3, and 4+ correct — all within the 2..10 option-count bound.
 *
 * Runs on every build with no Bedrock calls (see testing-and-evals steering).
 *
 * Validates: Requirements 5.1, 5.2, 5.3, 5.4
 */
class CorrectAnswerCountProperties {

    /**
     * Property 4 — acceptance half: a recognised format with the required correct-count is accepted.
     *
     * SINGLE_ANSWER with exactly one correct option (R5.1), or MULTIPLE_ANSWER with 2..3 correct
     * options inclusive (R5.3), always yields [ValidationResult.Valid].
     */
    @Property(tries = 200)
    fun `a format with the required correct count is accepted`(
        @ForAll("acceptedCountRequests") spec: CountSpec,
    ) {
        val result = ReviewRequestValidator.validate(spec.toRequest())

        val valid = assertInstanceOf(
            ValidationResult.Valid::class.java,
            result,
            "format=${spec.format} with correct=${spec.correctCount} of ${spec.optionCount} " +
                "options must be accepted",
        )
        assertTrue(valid.request.format == spec.format, "parsed format must match the submitted format")
    }

    /**
     * Property 4 — rejection half: a recognised format with the wrong correct-count is rejected with
     * the per-format rule message.
     *
     * SINGLE_ANSWER with a count other than one (R5.2), or MULTIPLE_ANSWER with fewer than two or more
     * than three (R5.4), yields [ValidationResult.Invalid] whose message states the per-format rule.
     */
    @Property(tries = 200)
    fun `a format with the wrong correct count is rejected with the per-format rule`(
        @ForAll("rejectedCountRequests") spec: CountSpec,
    ) {
        val result = ReviewRequestValidator.validate(spec.toRequest())

        val invalid = assertInstanceOf(
            ValidationResult.Invalid::class.java,
            result,
            "format=${spec.format} with correct=${spec.correctCount} of ${spec.optionCount} " +
                "options must be rejected",
        )
        val expectedRule = when (spec.format) {
            QuestionFormatDto.SINGLE_ANSWER -> "SINGLE_ANSWER questions require exactly one correct option."
            QuestionFormatDto.MULTIPLE_ANSWER ->
                "MULTIPLE_ANSWER questions require between two and three correct options."
        }
        assertTrue(
            invalid.message == expectedRule,
            "rejection message must state the per-format rule; was <${invalid.message}>",
        )
    }

    /**
     * A question whose every field other than the correct-answer count is valid: a non-blank stem,
     * [optionCount] options (2..10) with unique ids and valid text, of which the first [correctCount]
     * are marked correct, and no exam context. Only the per-format correct-count rule can fire.
     */
    data class CountSpec(
        val format: QuestionFormatDto,
        val optionCount: Int,
        val correctCount: Int,
    ) {
        fun toRequest(): ReviewRequest {
            val options = (0 until optionCount).map { index ->
                AnswerOptionDto(
                    id = "opt-$index",
                    text = "Option $index text",
                    isCorrect = index < correctCount,
                )
            }
            return ReviewRequest(
                stem = "A well-formed question stem.",
                options = options,
                format = format.name,
                examContext = null,
            )
        }
    }

    /** Builds a [CountSpec] with [optionCount] options and, per [correctCount], that many marked correct. */
    private fun specs(
        format: QuestionFormatDto,
        optionCount: Arbitrary<Int>,
        correctCount: (Int) -> Arbitrary<Int>,
    ): Arbitrary<CountSpec> =
        optionCount.flatMap { count ->
            correctCount(count).map { correct -> CountSpec(format, count, correct) }
        }

    /**
     * Requests whose correct-count is accepted: SINGLE_ANSWER with exactly 1 correct, or
     * MULTIPLE_ANSWER with 2..3 correct, both within a 2..10 option count.
     */
    @Provide
    fun acceptedCountRequests(): Arbitrary<CountSpec> {
        val single = specs(
            QuestionFormatDto.SINGLE_ANSWER,
            optionCount = Arbitraries.integers().between(2, 10),
        ) { Arbitraries.just(1) }

        val multiple = specs(
            QuestionFormatDto.MULTIPLE_ANSWER,
            optionCount = Arbitraries.integers().between(3, 10),
        ) { count -> Arbitraries.integers().between(2, minOf(3, count)) }

        return Arbitraries.oneOf(single, multiple)
    }

    /**
     * Requests whose correct-count is rejected: SINGLE_ANSWER with a count other than 1 (0 or 2+), or
     * MULTIPLE_ANSWER with a count outside 2..3 (0, 1, or 4+), all within a 2..10 option count.
     */
    @Provide
    fun rejectedCountRequests(): Arbitrary<CountSpec> {
        // SINGLE_ANSWER rejected: correct count in 0 or 2..optionCount (anything but exactly 1).
        val singleRejected = specs(
            QuestionFormatDto.SINGLE_ANSWER,
            optionCount = Arbitraries.integers().between(2, 10),
        ) { count ->
            Arbitraries.integers().between(0, count).filter { it != 1 }
        }

        // MULTIPLE_ANSWER rejected low: 0 or 1 correct.
        val multipleRejectedLow = specs(
            QuestionFormatDto.MULTIPLE_ANSWER,
            optionCount = Arbitraries.integers().between(2, 10),
        ) { Arbitraries.integers().between(0, 1) }

        // MULTIPLE_ANSWER rejected high: 4..optionCount correct (needs at least 4 options).
        val multipleRejectedHigh = specs(
            QuestionFormatDto.MULTIPLE_ANSWER,
            optionCount = Arbitraries.integers().between(4, 10),
        ) { count -> Arbitraries.integers().between(4, count) }

        return Arbitraries.oneOf(singleRejected, multipleRejectedLow, multipleRejectedHigh)
    }
}
