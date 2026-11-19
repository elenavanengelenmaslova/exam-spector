package nl.vintik.questiondoctor.infra.aws.api.mapping

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.questiondoctor.domain.model.DifficultyLevel
import nl.vintik.questiondoctor.domain.model.ExamContext
import nl.vintik.questiondoctor.domain.model.QuestionFormat
import nl.vintik.questiondoctor.infra.aws.api.dto.AnswerOptionDto
import nl.vintik.questiondoctor.infra.aws.api.dto.ExamContextDto
import nl.vintik.questiondoctor.infra.aws.api.dto.QuestionFormatDto
import nl.vintik.questiondoctor.infra.aws.api.dto.ReviewRequest
import nl.vintik.questiondoctor.infra.aws.api.validation.ReviewRequestValidator
import nl.vintik.questiondoctor.infra.aws.api.validation.ValidationResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull

/**
 * Property tests for [RequestMapper] faithful mapping (design Property 6).
 *
 * Feature: submit-question-for-review, Property 6: A valid request maps faithfully onto the domain
 * model. For any [ReviewRequest] that passes validation, the
 * [nl.vintik.questiondoctor.domain.model.QuestionUnderReview] produced by [RequestMapper] has: the
 * trimmed stem; one [nl.vintik.questiondoctor.domain.model.QuestionOption] per input option preserving
 * trimmed id, trimmed text, correctness flag, and trimmed explanation (blank/absent -> null); the
 * domain format from the reconciliation (SINGLE_ANSWER -> MULTIPLE_CHOICE,
 * MULTIPLE_ANSWER -> MULTIPLE_RESPONSE); and an examContext that is null when the request supplies none
 * and otherwise reproduces each present field (trimmed) with the mapped [DifficultyLevel] and trimmed
 * reference entries.
 *
 * To prove trimming, the generators deliberately pad fields with surrounding whitespace while keeping
 * the *trimmed* content within the validator's bounds and option ids unique after trim, so every
 * generated request validates. Each request is validated first (obtaining the
 * [nl.vintik.questiondoctor.infra.aws.api.validation.ValidatedReviewRequest] the mapper consumes) and
 * then mapped. Pure mapping — no Bedrock calls (see testing-and-evals steering).
 *
 * Validates: Requirements 2.1, 2.2, 3.4, 3.5, 6.1, 6.2, 6.3, 6.4, 6.5, 6.6, 6.7
 */
class FaithfulMappingProperties {

    /** Every generated request must validate, so mapping always has a validated input to consume. */
    @Property(tries = 200)
    fun `a valid request maps faithfully onto the domain model`(
        @ForAll("validRequests") request: ReviewRequest,
    ) {
        val validated = assertInstanceOf(
            ValidationResult.Valid::class.java,
            ReviewRequestValidator.validate(request),
            "generator must only produce requests that validate; got invalid for $request",
        ).request

        val domain = RequestMapper.toDomain(validated)

        // Stem is trimmed (R3.5).
        assertEquals(request.stem.orEmpty().trim(), domain.stem, "stem must be trimmed")

        // Format reconciliation (R2.1, R2.2).
        val expectedFormat = when (QuestionFormatDto.valueOf(request.format!!)) {
            QuestionFormatDto.SINGLE_ANSWER -> QuestionFormat.MULTIPLE_CHOICE
            QuestionFormatDto.MULTIPLE_ANSWER -> QuestionFormat.MULTIPLE_RESPONSE
        }
        assertEquals(expectedFormat, domain.format, "format must reconcile to the domain enum")

        // One QuestionOption per input option, preserving trimmed id/text, correctness, trimmed
        // explanation with blank/absent -> null (R3.4, R3.5).
        val inputOptions = request.options!!
        assertEquals(inputOptions.size, domain.options.size, "one domain option per input option")
        inputOptions.forEachIndexed { index, input ->
            val mapped = domain.options[index]
            assertEquals(input.id.orEmpty().trim(), mapped.id, "option $index id must be trimmed")
            assertEquals(input.text.orEmpty().trim(), mapped.text, "option $index text must be trimmed")
            assertEquals(input.isCorrect == true, mapped.isCorrect, "option $index correctness preserved")
            val expectedExplanation = input.explanation?.trim()?.ifBlank { null }
            assertEquals(
                expectedExplanation,
                mapped.explanation,
                "option $index explanation trimmed, blank/absent -> null",
            )
        }

        // Exam context mapping (R6.1-R6.7).
        assertExamContext(request.examContext, domain.examContext)
    }

    private fun assertExamContext(dto: ExamContextDto?, mapped: ExamContext?) {
        if (dto == null) {
            assertNull(mapped, "absent exam context must map to null (R6.1)")
            return
        }

        val examName = dto.examName?.trim()?.ifBlank { null }
        val examCode = dto.examCode?.trim()?.ifBlank { null }
        val objective = dto.objective?.trim()?.ifBlank { null }
        val styleGuidelines = dto.styleGuidelines?.trim()?.ifBlank { null }
        val referenceMaterial = dto.referenceMaterial.orEmpty().map { it.trim() }
        val targetDifficulty = dto.targetDifficulty?.let { DifficultyLevel.valueOf(it) }

        val allAbsent = examName == null &&
            examCode == null &&
            targetDifficulty == null &&
            objective == null &&
            styleGuidelines == null &&
            referenceMaterial.isEmpty()
        if (allAbsent) {
            assertNull(mapped, "an all-fields-absent exam context maps to null (R6.1)")
            return
        }

        val context = assertInstanceOf(
            ExamContext::class.java,
            mapped,
            "a non-empty exam context must map to a non-null ExamContext",
        )
        assertEquals(examName, context.examName, "examName trimmed/preserved (R6.2)")
        assertEquals(examCode, context.examCode, "examCode trimmed/preserved (R6.3)")
        assertEquals(targetDifficulty, context.targetDifficulty, "targetDifficulty mapped (R6.4)")
        assertEquals(objective, context.objective, "objective trimmed/preserved (R6.5)")
        assertEquals(styleGuidelines, context.styleGuidelines, "styleGuidelines trimmed/preserved (R6.6)")
        assertEquals(referenceMaterial, context.referenceMaterial, "reference entries trimmed (R6.7)")
    }

    // ---- Generators ---------------------------------------------------------------------------

    /**
     * A request that always validates. String fields are optionally padded with surrounding whitespace
     * (trimmed content kept within bounds) so the mapping's trimming is exercised; option ids are made
     * unique after trim by an index suffix and the per-format correct count is always satisfied.
     */
    @Provide
    fun validRequests(): Arbitrary<ReviewRequest> =
        Combinators.combine(
            padded(boundedText(1, 100)),
            formatAndOptions(),
            optionalExamContext(),
        ).`as` { stem, formatAndOptions, examContext ->
            ReviewRequest(
                stem = stem,
                options = formatAndOptions.second,
                format = formatAndOptions.first.name,
                examContext = examContext,
            )
        }

    private fun formatAndOptions(): Arbitrary<Pair<QuestionFormatDto, List<AnswerOptionDto>>> =
        Arbitraries.of(*QuestionFormatDto.entries.toTypedArray()).flatMap { format ->
            options(format).map { opts -> format to opts }
        }

    private fun options(format: QuestionFormatDto): Arbitrary<List<AnswerOptionDto>> =
        Arbitraries.integers().between(2, 10).flatMap { count ->
            val correctCount = when (format) {
                QuestionFormatDto.SINGLE_ANSWER -> 1
                QuestionFormatDto.MULTIPLE_ANSWER -> if (count >= 3) 3 else 2
            }
            Combinators.combine(
                padded(boundedText(1, 32)).list().ofSize(count),
                padded(boundedText(1, 100)).list().ofSize(count),
                optionalPaddedExplanation().list().ofSize(count),
            ).`as` { ids, texts, explanations ->
                (0 until count).map { i ->
                    AnswerOptionDto(
                        // Index suffix guarantees unique ids after trim (holds R4.5 valid).
                        id = "${ids[i].trim()}-$i",
                        text = texts[i],
                        isCorrect = i < correctCount,
                        explanation = explanations[i],
                    )
                }
            }
        }

    private fun optionalExamContext(): Arbitrary<ExamContextDto?> {
        val present: Arbitrary<ExamContextDto?> = Combinators.combine(
            optionalPadded(boundedText(1, 100)),
            optionalPadded(boundedText(1, 30)),
            optionalDifficulty(),
            optionalPadded(boundedText(1, 100)),
            optionalPadded(boundedText(1, 200)),
            optionalReferenceMaterial(),
        ).`as` { name, code, difficulty, objective, style, reference ->
            ExamContextDto(
                examName = name,
                examCode = code,
                targetDifficulty = difficulty,
                objective = objective,
                styleGuidelines = style,
                referenceMaterial = reference,
            )
        }
        return Arbitraries.oneOf(Arbitraries.just<ExamContextDto?>(null), present)
    }

    private fun optionalDifficulty(): Arbitrary<String?> =
        Arbitraries.oneOf(
            Arbitraries.just<String?>(null),
            Arbitraries.of(*DifficultyLevel.entries.toTypedArray()).map { it.name as String? },
        )

    private fun optionalReferenceMaterial(): Arbitrary<List<String>?> {
        val present: Arbitrary<List<String>?> =
            padded(boundedText(1, 100)).list().ofMinSize(1).ofMaxSize(20).map { it as List<String>? }
        return Arbitraries.oneOf(Arbitraries.just<List<String>?>(null), present)
    }

    /** A trimmed-non-blank base string of [min]..[max] visible characters. */
    private fun boundedText(min: Int, max: Int): Arbitrary<String> =
        Arbitraries.strings().withCharRange('a', 'z').ofMinLength(min).ofMaxLength(max)

    /** Optionally pads [base] with surrounding whitespace so mapping's trimming is exercised. */
    private fun padded(base: Arbitrary<String>): Arbitrary<String> =
        Combinators.combine(whitespace(), base, whitespace()).`as` { pre, core, post -> pre + core + post }

    private fun optionalPadded(base: Arbitrary<String>): Arbitrary<String?> =
        Arbitraries.oneOf(Arbitraries.just<String?>(null), padded(base).map { it as String? })

    /**
     * Either absent, or a padded non-blank explanation. Deliberately never a blank-only string: a blank
     * explanation would be a *validation* failure, which this valid-request generator must avoid. The
     * blank-explanation -> null mapping is still exercised via the absent branch (absent -> null) and
     * the surrounding-whitespace padding (which the mapper trims away).
     */
    private fun optionalPaddedExplanation(): Arbitrary<String?> =
        Arbitraries.oneOf(Arbitraries.just<String?>(null), padded(boundedText(1, 100)).map { it as String? })

    private fun whitespace(): Arbitrary<String> =
        Arbitraries.of(" ", "", "  ", "\t", " \n ", "\t ")
}
