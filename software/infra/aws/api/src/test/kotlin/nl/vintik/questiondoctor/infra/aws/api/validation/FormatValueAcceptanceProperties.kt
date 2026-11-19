package nl.vintik.questiondoctor.infra.aws.api.validation

import nl.vintik.questiondoctor.infra.aws.api.dto.AnswerOptionDto
import nl.vintik.questiondoctor.infra.aws.api.dto.QuestionFormatDto
import nl.vintik.questiondoctor.infra.aws.api.dto.ReviewRequest
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Property 3: Format value is accepted iff it is one of the two API values.
 *
 * For any `format` string that is not exactly `SINGLE_ANSWER` or `MULTIPLE_ANSWER` (including null and
 * empty), the validator returns [ValidationResult.Invalid] with a message that identifies the
 * missing/invalid format and lists the permitted values; and for either valid value the format check
 * passes (the request validates as a whole, since all other fields are kept valid and the
 * correct-answer count is made to match the chosen format so the per-format count rule is not tripped).
 *
 * Only the format rule is exercised here: every other field is held valid. Runs on every build with no
 * Bedrock calls (see testing-and-evals steering).
 *
 * Validates: Requirements 2.3, 2.4
 */
class FormatValueAcceptanceProperties {

    /** The two permitted format names the Invalid message must list. */
    private val permittedFormats = QuestionFormatDto.entries.map { it.name }

    /**
     * Rejecting half: any format string other than exactly `SINGLE_ANSWER` / `MULTIPLE_ANSWER`,
     * including null and empty, yields Invalid with a format message listing the permitted values.
     *
     * The rest of the request is valid (two distinct options, one correct), so the only possible
     * failure is the format rule — and since format is checked first, the message is the format message
     * regardless of the correct-answer count.
     */
    @Property(tries = 200)
    fun `any format that is not one of the two API values is rejected with a format message`(
        @ForAll("invalidFormats") format: String?,
    ) {
        val request = ReviewRequest(
            stem = "What does S3 stand for?",
            options = validTwoOptions(),
            format = format,
        )

        val result = ReviewRequestValidator.validate(request)

        val invalid = assertInstanceOf(
            ValidationResult.Invalid::class.java,
            result,
            "format=<$format> is neither SINGLE_ANSWER nor MULTIPLE_ANSWER so it must be rejected",
        )
        assertTrue(
            invalid.message.contains("format", ignoreCase = true),
            "message must identify the invalid/missing format, was: '${invalid.message}'",
        )
        permittedFormats.forEach { permitted ->
            assertTrue(
                invalid.message.contains(permitted),
                "message must list the permitted value '$permitted', was: '${invalid.message}'",
            )
        }
    }

    /**
     * Accepting half: each of the two valid format values passes the format check. With every other
     * field valid and the correct-answer count matched to the chosen format, the request validates as
     * a whole (the format check could only have rejected it, so a Valid result proves it passed).
     */
    @Property(tries = 200)
    fun `either valid format value passes the format check`(
        @ForAll("validFormats") format: QuestionFormatDto,
    ) {
        val options = when (format) {
            QuestionFormatDto.SINGLE_ANSWER -> validTwoOptions()
            QuestionFormatDto.MULTIPLE_ANSWER -> validTwoCorrectOptions()
        }
        val request = ReviewRequest(
            stem = "What does S3 stand for?",
            options = options,
            format = format.name,
        )

        val result = ReviewRequestValidator.validate(request)

        assertInstanceOf(
            ValidationResult.Valid::class.java,
            result,
            "format=${format.name} is a valid API value and all other fields are valid, so it must pass",
        )
    }

    /** Two distinct, valid options with exactly one correct — valid for SINGLE_ANSWER. */
    private fun validTwoOptions(): List<AnswerOptionDto> = listOf(
        AnswerOptionDto(id = "A", text = "Simple Storage Service", isCorrect = true),
        AnswerOptionDto(id = "B", text = "Simple Server Store", isCorrect = false),
    )

    /** Two distinct, valid options both correct — valid for MULTIPLE_ANSWER (count 2 is in 2..3). */
    private fun validTwoCorrectOptions(): List<AnswerOptionDto> = listOf(
        AnswerOptionDto(id = "A", text = "Simple Storage Service", isCorrect = true),
        AnswerOptionDto(id = "B", text = "Scalable object storage", isCorrect = true),
    )

    /**
     * Format values that must be rejected: null, empty, and any non-empty string that is not exactly
     * one of the two permitted names. Case variants of the valid names (e.g. `single_answer`) are
     * included via the general string generator, which never produces the exact uppercase names.
     */
    @Provide
    fun invalidFormats(): Arbitrary<String?> {
        val absentOrEmpty: Arbitrary<String?> = Arbitraries.of(null, "")
        val arbitrary: Arbitrary<String?> = Arbitraries.strings()
            .ofMinLength(1)
            .ofMaxLength(30)
            .filter { it !in permittedFormats }
            .map { it as String? }
        return Arbitraries.oneOf(absentOrEmpty, arbitrary)
    }

    /** The two valid API format values. */
    @Provide
    fun validFormats(): Arbitrary<QuestionFormatDto> = Arbitraries.of(*QuestionFormatDto.entries.toTypedArray())
}
