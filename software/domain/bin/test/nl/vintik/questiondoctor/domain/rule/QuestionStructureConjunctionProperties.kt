package nl.vintik.questiondoctor.domain.rule

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.questiondoctor.domain.model.QuestionFormat
import nl.vintik.questiondoctor.domain.model.QuestionOption
import nl.vintik.questiondoctor.domain.model.QuestionUnderReview
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Property test for [QuestionStructure.validate] (review-engine design Property 1).
 *
 * **Feature: review-engine, Property 1: Structural validity is exactly the conjunction of all
 * invariants.**
 *
 * For an arbitrary [QuestionUnderReview], the validator reports [StructuralValidation.Valid] **if and
 * only if** every structural invariant (Req 1.2–1.9) holds, and [StructuralValidation.Invalid]
 * otherwise (Req 1.10). The test computes each invariant independently — an oracle that re-derives the
 * same trimmed-comparison rules without reusing the validator's internal collection logic — and
 * asserts the validator's verdict equals the conjunction of those oracles.
 *
 * The generator deliberately spans the whole input space: blank and non-blank stems, zero to several
 * options, both formats, and ids/texts that may be blank, whitespace-padded, or colliding after trim,
 * so both the valid and every invalid combination are exercised across the ≥ 100 iterations.
 *
 * Pure domain logic only — no Bedrock calls (see testing-and-evals steering).
 *
 * Validates: Requirements 1.2, 1.3, 1.4, 1.5, 1.6, 1.7, 1.8, 1.9, 1.10
 */
class QuestionStructureConjunctionProperties {

    @Property(tries = 200)
    fun `a question is Valid if and only if every structural invariant holds`(
        @ForAll("questions") question: QuestionUnderReview,
    ) {
        val expectedValid = allInvariantsHold(question)
        val actual = QuestionStructure.validate(question)

        assertEquals(
            expectedValid,
            actual is StructuralValidation.Valid,
            "validate must report Valid iff all invariants hold. " +
                "oracle expectedValid=$expectedValid, actual=$actual, question=${question.describe()}",
        )

        // The sealed result is total: not-Valid must be Invalid carrying at least one violation.
        if (!expectedValid) {
            assertTrue(
                actual is StructuralValidation.Invalid && actual.violations.isNotEmpty(),
                "a question that violates at least one invariant must be Invalid with violations, " +
                    "got $actual for ${question.describe()}",
            )
        }
    }

    // --- Independent oracle: each invariant re-derived from the spec, trimmed-comparison based ------

    private fun allInvariantsHold(q: QuestionUnderReview): Boolean =
        stemPresent(q) &&
            enoughOptions(q) &&
            formatCorrectCountHolds(q) &&
            noBlankOptionId(q) &&
            optionIdsUnique(q) &&
            noBlankOptionText(q) &&
            optionTextsUnique(q)

    /** 1.2 — stem non-blank after trim. */
    private fun stemPresent(q: QuestionUnderReview): Boolean = q.stem.isNotBlank()

    /** 1.3 — at least [QuestionStructure.MIN_OPTIONS] options. */
    private fun enoughOptions(q: QuestionUnderReview): Boolean =
        q.options.size >= QuestionStructure.MIN_OPTIONS

    /** 1.4 / 1.5 — per-format correct-count rule. */
    private fun formatCorrectCountHolds(q: QuestionUnderReview): Boolean {
        val correct = q.options.count { it.isCorrect }
        return when (q.format) {
            QuestionFormat.MULTIPLE_CHOICE -> correct == 1
            QuestionFormat.MULTIPLE_RESPONSE -> correct >= 2
        }
    }

    /** 1.6 — no option id blank after trim. */
    private fun noBlankOptionId(q: QuestionUnderReview): Boolean =
        q.options.none { it.id.isBlank() }

    /** 1.7 — option ids unique after trim, ignoring blanks (blanks are the 1.6 concern). */
    private fun optionIdsUnique(q: QuestionUnderReview): Boolean =
        !hasDuplicateTrimmed(q.options.map { it.id })

    /** 1.8 — no option text blank after trim. */
    private fun noBlankOptionText(q: QuestionUnderReview): Boolean =
        q.options.none { it.text.isBlank() }

    /** 1.9 — option texts unique after trim, ignoring blanks (blanks are the 1.8 concern). */
    private fun optionTextsUnique(q: QuestionUnderReview): Boolean =
        !hasDuplicateTrimmed(q.options.map { it.text })

    /** True when some non-blank trimmed value appears two or more times. */
    private fun hasDuplicateTrimmed(values: List<String>): Boolean =
        values.map { it.trim() }
            .filter { it.isNotEmpty() }
            .groupingBy { it }
            .eachCount()
            .any { it.value >= 2 }

    private fun QuestionUnderReview.describe(): String =
        "stem='${stem}', format=$format, options=" +
            options.joinToString(prefix = "[", postfix = "]") {
                "(id='${it.id}', text='${it.text}', correct=${it.isCorrect})"
            }

    // --- Generators spanning the full input space -------------------------------------------------

    /**
     * Questions across the whole space: a stem that may be blank, 0..5 options whose id/text may be
     * blank, padded, or repeated, and either format. This lets the conjunction be satisfied or any
     * subset of invariants be violated, independently of the others.
     */
    @Provide
    fun questions(): Arbitrary<QuestionUnderReview> {
        val stems: Arbitrary<String> = Arbitraries.of(
            "A valid exam question stem?",
            "Another well-formed stem.",
            "",
            "   ",
            "\t\n",
        )
        val options: Arbitrary<List<QuestionOption>> = option().list().ofMinSize(0).ofMaxSize(5)
        val formats: Arbitrary<QuestionFormat> = Arbitraries.of(*QuestionFormat.entries.toTypedArray())

        return Combinators.combine(stems, options, formats).`as` { stem, opts, format ->
            QuestionUnderReview(stem = stem, options = opts, format = format, examContext = null)
        }
    }

    /**
     * A single option whose id and text are each drawn from a small pool mixing non-blank values,
     * blanks, whitespace, and a shared "collision" value — so duplicates after trim arise naturally —
     * and whose correctness flag varies so per-format correct counts range over 0..all.
     */
    @Provide
    fun option(): Arbitrary<QuestionOption> {
        val ids: Arbitrary<String> = Arbitraries.of(
            "A", "B", "C", "dup", " dup ", "", "  ", "\t",
        )
        val texts: Arbitrary<String> = Arbitraries.of(
            "First option", "Second option", "Third option",
            "same text", " same text ", "", "   ",
        )
        val correctness: Arbitrary<Boolean> = Arbitraries.of(true, false)

        return Combinators.combine(ids, texts, correctness).`as` { id, text, correct ->
            QuestionOption(id = id, text = text, isCorrect = correct, explanation = null)
        }
    }
}
