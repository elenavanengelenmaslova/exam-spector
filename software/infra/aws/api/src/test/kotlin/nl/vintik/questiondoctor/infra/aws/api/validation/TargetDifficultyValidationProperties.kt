package nl.vintik.questiondoctor.infra.aws.api.validation

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.questiondoctor.domain.model.DifficultyLevel
import nl.vintik.questiondoctor.infra.aws.api.dto.AnswerOptionDto
import nl.vintik.questiondoctor.infra.aws.api.dto.ExamContextDto
import nl.vintik.questiondoctor.infra.aws.api.dto.QuestionFormatDto
import nl.vintik.questiondoctor.infra.aws.api.dto.ReviewRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Property test for target-difficulty acceptance (design Property 5).
 *
 * Property 5: a supplied `targetDifficulty` is accepted iff it is exactly one of `FOUNDATIONAL`,
 * `ASSOCIATE`, `PROFESSIONAL`, or `EXPERT` (compared case-sensitively). An invalid value yields
 * `Invalid` with a message listing the permitted values; a valid value resolves to the matching
 * [DifficultyLevel] on the [ValidationResult.Valid] result.
 *
 * Every other field in the request is kept valid and an [ExamContextDto] is always present, so that
 * target-difficulty is the only thing under test and is actually evaluated by the validator.
 *
 * Pure validation only — no Bedrock calls (see testing-and-evals steering).
 *
 * Validates: Requirements 6.8
 */
class TargetDifficultyValidationProperties {

    /**
     * For any `targetDifficulty` string that is not one of the four permitted level names, validation
     * returns `Invalid` with a message listing the permitted values.
     */
    @Property(tries = 200)
    fun `an invalid target difficulty is rejected with a message listing the permitted values`(
        @ForAll("invalidDifficulties") difficulty: String,
    ) {
        val result = ReviewRequestValidator.validate(requestWithDifficulty(difficulty))

        assertTrue(
            result is ValidationResult.Invalid,
            "targetDifficulty=<$difficulty> is not a permitted level so validation must fail",
        )
        val message = (result as ValidationResult.Invalid).message
        DifficultyLevel.entries.forEach { level ->
            assertTrue(
                message.contains(level.name),
                "rejection message must list permitted value ${level.name}, was: $message",
            )
        }
    }

    /**
     * For any of the four permitted level names, validation succeeds and the resolved
     * [DifficultyLevel] on the `Valid` result matches the supplied value.
     */
    @Property(tries = 200)
    fun `each permitted target difficulty resolves to the matching DifficultyLevel`(
        @ForAll("validDifficulties") level: DifficultyLevel,
    ) {
        val result = ReviewRequestValidator.validate(requestWithDifficulty(level.name))

        assertTrue(
            result is ValidationResult.Valid,
            "targetDifficulty=<${level.name}> is a permitted level so validation must succeed",
        )
        assertEquals(
            level,
            (result as ValidationResult.Valid).request.targetDifficulty,
            "the resolved target difficulty must match the supplied level name",
        )
    }

    /**
     * A request that is valid in every respect except possibly the target difficulty, with an exam
     * context always present so [targetDifficulty] is evaluated.
     */
    private fun requestWithDifficulty(difficulty: String): ReviewRequest =
        ReviewRequest(
            stem = "Which service runs code without provisioning servers?",
            options = listOf(
                AnswerOptionDto(id = "A", text = "AWS Lambda", isCorrect = true),
                AnswerOptionDto(id = "B", text = "Amazon EC2", isCorrect = false),
            ),
            format = QuestionFormatDto.SINGLE_ANSWER.name,
            examContext = ExamContextDto(
                examName = "AWS Certified AI Practitioner",
                targetDifficulty = difficulty,
            ),
        )

    /** The four permitted difficulty levels. */
    @Provide
    fun validDifficulties(): Arbitrary<DifficultyLevel> = Arbitraries.of(DifficultyLevel.entries)

    /**
     * Arbitrary strings that are never one of the four permitted level names. Includes random strings
     * (filtered) and deliberate near-misses such as wrong case and surrounding whitespace, since the
     * comparison is case-sensitive and the validator does not trim the raw enum value.
     */
    @Provide
    fun invalidDifficulties(): Arbitrary<String> {
        val permittedNames = DifficultyLevel.entries.map { it.name }.toSet()
        val randomStrings: Arbitrary<String> =
            Arbitraries.strings().ofMinLength(1).ofMaxLength(50).filter { it !in permittedNames }
        val nearMisses: Arbitrary<String> = Arbitraries.of(
            "foundational",
            "Foundational",
            "ASSOCIATE ",
            " EXPERT",
            "PROFESSIONAL_LEVEL",
            "BEGINNER",
            "ADVANCED",
        )
        return Arbitraries.oneOf(randomStrings, nearMisses)
    }
}
