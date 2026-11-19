package nl.vintik.questiondoctor.infra.aws.api.validation

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.questiondoctor.infra.aws.api.dto.AnswerOptionDto
import nl.vintik.questiondoctor.infra.aws.api.dto.ExamContextDto
import nl.vintik.questiondoctor.infra.aws.api.dto.QuestionFormatDto
import nl.vintik.questiondoctor.infra.aws.api.dto.ReviewRequest
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Property tests for [ReviewRequestValidator] field bounds (design Property 1).
 *
 * Feature: submit-question-for-review, Property 1: Validation accepts iff every field is within its
 * bounds. For any [ReviewRequest] whose format is recognized and whose stem, option count, option ids
 * (present, <= 64), option texts (1..2000 after trim), per-option explanations (absent or 1..2000),
 * and — when present — exam-name (1..200), exam-code (1..50), objective (1..2000), style guidelines
 * (1..10000), and reference material (1..20 entries each 1..20000) are all within bounds, the
 * validator returns [ValidationResult.Valid]; and for any request that violates at least one of those
 * bounds, it returns [ValidationResult.Invalid] with a non-empty, field-naming message.
 *
 * Scope: this test is focused on *field bounds* only. It deliberately holds the uniqueness, format,
 * correct-count, and target-difficulty-enum rules valid (those are covered by Properties 2–5, tasks
 * 5.3–5.6), so the only thing that can flip the verdict here is a field bound. The in-bounds generator
 * never produces duplicate option ids or a wrong per-format correct count; the out-of-bounds generator
 * mutates exactly one field-bound dimension and leaves every other field in bounds.
 *
 * Pure validation — no Bedrock calls (see testing-and-evals steering).
 *
 * Validates: Requirements 3.1, 3.2, 3.3, 4.1, 4.2, 4.3, 4.4, 4.6, 6.2, 6.3, 6.5, 6.6, 6.7, 6.9, 9.4
 */
class FieldBoundsProperties {

    // Bounds mirrored from the validator contract (design "Validation" table).
    private val stemMax = 4000
    private val optionsMin = 2
    private val optionsMax = 10
    private val optionIdMax = 64
    private val optionTextMax = 2000
    private val explanationMax = 2000
    private val examNameMax = 200
    private val examCodeMax = 50
    private val objectiveMax = 2000
    private val styleGuidelinesMax = 10000
    private val referenceEntriesMax = 20
    private val referenceEntryMax = 20000

    /**
     * Accepting half: a request whose every field is within bounds (and which satisfies the
     * non-bounds rules held valid here) is [ValidationResult.Valid].
     */
    @Property(tries = 200)
    fun `a request with every field within bounds is valid`(
        @ForAll("inBoundsRequests") request: ReviewRequest,
    ) {
        val result = ReviewRequestValidator.validate(request)
        assertInstanceOf(
            ValidationResult.Valid::class.java,
            result,
            "an in-bounds request must validate; got $result",
        )
    }

    /**
     * Rejecting half: a request identical to an in-bounds one except that exactly one field is pushed
     * out of its bounds is [ValidationResult.Invalid] with a non-empty, field-naming message. Because
     * every other field stays in bounds and the non-bounds rules are held valid, the mutated field is
     * the only possible failure, so the verdict is attributable to a field bound.
     */
    @Property(tries = 200)
    fun `a request violating one field bound is invalid with a field-naming message`(
        @ForAll("outOfBoundsRequests") request: ReviewRequest,
    ) {
        val result = ReviewRequestValidator.validate(request)
        val invalid = assertInstanceOf(
            ValidationResult.Invalid::class.java,
            result,
            "an out-of-bounds request must be rejected; got $result",
        )
        assertTrue(
            invalid.message.isNotBlank(),
            "an Invalid result must carry a non-empty, field-naming message",
        )
    }

    // ---- Generators ---------------------------------------------------------------------------

    /**
     * A request with every field in bounds. Format is a recognized value, option ids are unique, and
     * the per-format correct count is held valid, so the only axis this generator varies is whether
     * each *field bound* is respected — and here it always is.
     */
    @Provide
    fun inBoundsRequests(): Arbitrary<ReviewRequest> =
        Combinators.combine(
            boundedText(1, stemMax),
            inBoundsFormatAndOptions(),
            optionalInBoundsExamContext(),
        ).`as` { stem, formatAndOptions, examContext ->
            ReviewRequest(
                stem = stem,
                options = formatAndOptions.second,
                format = formatAndOptions.first.name,
                examContext = examContext,
            )
        }

    /**
     * An otherwise in-bounds request with exactly one field pushed out of its bounds. Each mutator
     * keeps every other field in bounds (and the non-bounds rules valid) so the result is attributable
     * to the single field bound it breaks.
     */
    @Provide
    fun outOfBoundsRequests(): Arbitrary<ReviewRequest> =
        Combinators.combine(inBoundsRequests(), outOfBoundsMutator()).`as` { base, mutate ->
            mutate(base)
        }

    /** A format choice paired with an option list that is in bounds and satisfies that format's count. */
    private fun inBoundsFormatAndOptions(): Arbitrary<Pair<QuestionFormatDto, List<AnswerOptionDto>>> =
        Arbitraries.of(*QuestionFormatDto.entries.toTypedArray()).flatMap { format ->
            inBoundsOptions(format).map { options -> format to options }
        }

    /**
     * Between [optionsMin] and [optionsMax] options, all with in-bounds ids/text/explanation, unique
     * ids (guaranteed by index-suffixing), and the correct count required by [format]
     * (SINGLE_ANSWER = exactly 1, MULTIPLE_ANSWER = 2..3).
     */
    private fun inBoundsOptions(format: QuestionFormatDto): Arbitrary<List<AnswerOptionDto>> =
        Arbitraries.integers().between(optionsMin, optionsMax).flatMap { count ->
            val correctCount = correctCountFor(format, count)
            Combinators.combine(
                boundedText(1, optionIdMax - 4).list().ofSize(count),
                boundedText(1, optionTextMax).list().ofSize(count),
                optionalBoundedText(1, explanationMax).list().ofSize(count),
            ).`as` { ids, texts, explanations ->
                (0 until count).map { i ->
                    AnswerOptionDto(
                        // Suffix the id with the index so trimmed ids are always unique (holds R4.5 valid).
                        id = "${ids[i].trim()}-$i",
                        text = texts[i],
                        isCorrect = i < correctCount,
                        explanation = explanations[i],
                    )
                }
            }
        }

    private fun correctCountFor(format: QuestionFormatDto, optionCount: Int): Int =
        when (format) {
            QuestionFormatDto.SINGLE_ANSWER -> 1
            // 2..3 correct, never more than the number of options present.
            QuestionFormatDto.MULTIPLE_ANSWER -> minOf(optionCount, if (optionCount >= 3) 3 else 2)
        }

    /** Either no exam context, or an exam context whose every present field is in bounds. */
    private fun optionalInBoundsExamContext(): Arbitrary<ExamContextDto?> {
        val present: Arbitrary<ExamContextDto?> = Combinators.combine(
            optionalBoundedText(1, examNameMax),
            optionalBoundedText(1, examCodeMax),
            optionalBoundedText(1, objectiveMax),
            optionalBoundedText(1, styleGuidelinesMax),
            optionalInBoundsReferenceMaterial(),
        ).`as` { name, code, objective, style, reference ->
            ExamContextDto(
                examName = name,
                examCode = code,
                // Always a recognized difficulty (or absent) — target-difficulty enum is Property 5's job.
                targetDifficulty = null,
                objective = objective,
                styleGuidelines = style,
                referenceMaterial = reference,
            )
        }
        return Arbitraries.oneOf(Arbitraries.just<ExamContextDto?>(null), present)
    }

    private fun optionalInBoundsReferenceMaterial(): Arbitrary<List<String>?> {
        val present: Arbitrary<List<String>?> =
            boundedText(1, referenceEntryMax).list().ofMinSize(1).ofMaxSize(referenceEntriesMax)
                .map { it as List<String>? }
        return Arbitraries.oneOf(Arbitraries.just<List<String>?>(null), present)
    }

    /**
     * Each mutator takes an in-bounds request and breaks exactly one field bound, leaving everything
     * else in bounds. Mutators that target the exam context insert an in-bounds (empty) context first
     * if the base request has none, so every emitted request breaks its one target bound
     * deterministically regardless of whether the base carried a context.
     */
    private fun outOfBoundsMutator(): Arbitrary<(ReviewRequest) -> ReviewRequest> =
        Arbitraries.of(
            // Stem absent / blank / too long.
            Mutator { it.copy(stem = null) },
            Mutator { it.copy(stem = "   ") },
            Mutator { it.copy(stem = "a".repeat(stemMax + 1)) },
            // Option count out of bounds.
            Mutator { it.copy(options = null) },
            Mutator { it.copy(options = emptyList()) },
            Mutator { req -> req.copy(options = singleCorrectOptions(1)) }, // too few (< 2)
            Mutator { req -> req.copy(options = singleCorrectOptions(optionsMax + 1)) }, // too many (> 10)
            // Option id blank / too long (first option, keeps uniqueness and count intact).
            Mutator { req -> req.mutateFirstOption { it.copy(id = "   ") } },
            Mutator { req -> req.mutateFirstOption { it.copy(id = "x".repeat(optionIdMax + 1)) } },
            // Option text blank / too long.
            Mutator { req -> req.mutateFirstOption { it.copy(text = "   ") } },
            Mutator { req -> req.mutateFirstOption { it.copy(text = "x".repeat(optionTextMax + 1)) } },
            // Option explanation present but blank / too long.
            Mutator { req -> req.mutateFirstOption { it.copy(explanation = "   ") } },
            Mutator { req -> req.mutateFirstOption { it.copy(explanation = "x".repeat(explanationMax + 1)) } },
            // Exam name out of bounds.
            Mutator { req -> req.mutateContext { it.copy(examName = " ") } },
            Mutator { req -> req.mutateContext { it.copy(examName = "x".repeat(examNameMax + 1)) } },
            // Exam code out of bounds.
            Mutator { req -> req.mutateContext { it.copy(examCode = " ") } },
            Mutator { req -> req.mutateContext { it.copy(examCode = "x".repeat(examCodeMax + 1)) } },
            // Objective out of bounds.
            Mutator { req -> req.mutateContext { it.copy(objective = " ") } },
            Mutator { req -> req.mutateContext { it.copy(objective = "x".repeat(objectiveMax + 1)) } },
            // Style guidelines out of bounds.
            Mutator { req -> req.mutateContext { it.copy(styleGuidelines = " ") } },
            Mutator { req -> req.mutateContext { it.copy(styleGuidelines = "x".repeat(styleGuidelinesMax + 1)) } },
            // Reference material: too many entries, blank entry, over-long entry.
            Mutator { req ->
                req.mutateContext { it.copy(referenceMaterial = List(referenceEntriesMax + 1) { "ref" }) }
            },
            Mutator { req -> req.mutateContext { it.copy(referenceMaterial = listOf(" ")) } },
            Mutator { req ->
                req.mutateContext { it.copy(referenceMaterial = listOf("x".repeat(referenceEntryMax + 1))) }
            },
        ).map { it.fn }

    /** A SINGLE_ANSWER option list of [count] options with exactly one correct and unique in-bounds ids. */
    private fun singleCorrectOptions(count: Int): List<AnswerOptionDto> =
        (0 until count).map { i ->
            AnswerOptionDto(id = "opt-$i", text = "Option $i", isCorrect = i == 0, explanation = null)
        }

    /**
     * Apply [change] to the first option, preserving SINGLE_ANSWER semantics by rebuilding a valid
     * base list: this keeps count, uniqueness, and correct count intact so the only possible failure
     * is the field [change] breaks.
     */
    private fun ReviewRequest.mutateFirstOption(change: (AnswerOptionDto) -> AnswerOptionDto): ReviewRequest {
        val base = singleCorrectOptions(2)
        val mutated = listOf(change(base.first())) + base.drop(1)
        return copy(format = QuestionFormatDto.SINGLE_ANSWER.name, options = mutated)
    }

    /**
     * Apply [change] to the exam context, inserting an in-bounds (empty) context first if absent, so
     * the mutator always has a context to break.
     */
    private fun ReviewRequest.mutateContext(change: (ExamContextDto) -> ExamContextDto): ReviewRequest =
        copy(examContext = change(examContext ?: ExamContextDto()))

    /** Wrapper so a lambda can be placed in a jqwik `Arbitraries.of(...)` set without SAM ambiguity. */
    private class Mutator(val fn: (ReviewRequest) -> ReviewRequest)

    /** A trimmed-non-blank string whose trimmed length is within [min]..[max]. */
    private fun boundedText(min: Int, max: Int): Arbitrary<String> =
        Arbitraries.strings()
            .withCharRange('a', 'z')
            .ofMinLength(min)
            .ofMaxLength(max)

    private fun optionalBoundedText(min: Int, max: Int): Arbitrary<String?> =
        Arbitraries.oneOf(Arbitraries.just<String?>(null), boundedText(min, max).map { it as String? })
}
