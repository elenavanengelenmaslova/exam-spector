package nl.vintik.questiondoctor.domain.rule

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.questiondoctor.domain.model.QuestionFormat
import nl.vintik.questiondoctor.domain.model.QuestionOption
import nl.vintik.questiondoctor.domain.model.QuestionUnderReview
import nl.vintik.questiondoctor.domain.rule.StructuralViolation.Code
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Property 2 for [QuestionStructure.validate]: **all violations are reported, not just the first.**
 *
 * For any question that deliberately breaks two or more *distinct* structural invariants at once, the
 * [StructuralValidation.Invalid] result must carry a distinct [StructuralViolation.Code] for **every**
 * invariant that was broken — the validator never stops at the first failing rule (Req 1.12).
 *
 * ## Strategy
 *
 * The test is built from independent **violation injectors**, each of which transforms a known-valid
 * base question so that it breaks exactly one invariant and emits exactly one [Code]. A property run
 * picks a subset of two or more injectors, applies them all, and asserts the result's code set is a
 * superset of the injected codes. Because each injector forces its own code regardless of the others,
 * the expected set is exactly the set of chosen injectors' codes.
 *
 * Injectors are designed to be mutually independent on a four-option base so they compose without one
 * suppressing another. The one real coupling — the two "duplicate" injectors need at least two option
 * slots, which [Code.TOO_FEW_OPTIONS] removes — is handled in the generator: when `TOO_FEW_OPTIONS` is
 * chosen, the duplicate-id/duplicate-text injectors are not combined with it.
 *
 * Pure domain validation only — no Bedrock calls (see testing-and-evals steering).
 *
 * Validates: Requirements 1.12
 */
class AllViolationsReportedPropertyTest {

    @Property(tries = 300)
    fun `every distinct invariant broken is reported, never first-fail-only`(
        @ForAll("multiViolationScenarios") scenario: Scenario,
    ) {
        val question = scenario.build()

        val result = assertInstanceOf(
            StructuralValidation.Invalid::class.java,
            QuestionStructure.validate(question),
            "a question breaking ${scenario.expectedCodes} must be Invalid",
        )

        val reported = result.violations.map { it.code }.toSet()
        assertTrue(
            reported.containsAll(scenario.expectedCodes),
            "all injected invariants must be reported; expected at least ${scenario.expectedCodes} " +
                "but got $reported (missing ${scenario.expectedCodes - reported})",
        )
    }

    /**
     * A choice of two or more injectors applied to the valid base, together with the set of distinct
     * codes they are expected to produce. [build] applies every injector to the base in turn.
     */
    data class Scenario(val injectors: List<Injector>) {
        val expectedCodes: Set<Code> = injectors.map { it.code }.toSet()

        fun build(): QuestionUnderReview = injectors.fold(validBase()) { q, injector -> injector.apply(q) }
    }

    /** One transform that breaks a single invariant and is expected to emit a single [code]. */
    enum class Injector(val code: Code, val apply: (QuestionUnderReview) -> QuestionUnderReview) {
        /** Blank the stem (Req 1.2). */
        STEM_BLANK(Code.STEM_BLANK, { it.copy(stem = "   ") }),

        /**
         * Keep a single option so the count drops below [QuestionStructure.MIN_OPTIONS] (Req 1.3).
         * The retained option stays well-formed; the generator never pairs this with the duplicate
         * injectors, which need at least two option slots.
         */
        TOO_FEW_OPTIONS(Code.TOO_FEW_OPTIONS, { it.copy(options = it.options.take(1)) }),

        /**
         * Make a MULTIPLE_CHOICE question carry a correct-count other than one (Req 1.4). It marks the
         * first option (the base's only correct one) incorrect, leaving zero correct. Targeting option
         * 0 — which survives [TOO_FEW_OPTIONS] — keeps this independent of the option-count injector in
         * either application order: the result always has zero correct options, never exactly one.
         */
        MULTIPLE_CHOICE_NOT_ONE_CORRECT(
            Code.MULTIPLE_CHOICE_NOT_ONE_CORRECT,
            { q -> q.copy(options = q.options.mapIndexed { i, o -> if (i == 0) o.copy(isCorrect = false) else o }) },
        ),

        /** Blank the first option's id (Req 1.6). */
        OPTION_ID_BLANK(
            Code.OPTION_ID_BLANK,
            { q -> q.copy(options = q.options.mapIndexed { i, o -> if (i == 0) o.copy(id = " ") else o }) },
        ),

        /** Point the third option's id at the second option's id so two ids collide (Req 1.7). */
        DUPLICATE_OPTION_ID(
            Code.DUPLICATE_OPTION_ID,
            { q -> q.copy(options = q.options.mapIndexed { i, o -> if (i == 2) o.copy(id = q.options[1].id) else o }) },
        ),

        /** Blank the first option's text (Req 1.8). */
        OPTION_TEXT_BLANK(
            Code.OPTION_TEXT_BLANK,
            { q -> q.copy(options = q.options.mapIndexed { i, o -> if (i == 0) o.copy(text = "\t") else o }) },
        ),

        /** Point the third option's text at the second option's text so two texts collide (Req 1.9). */
        DUPLICATE_OPTION_TEXT(
            Code.DUPLICATE_OPTION_TEXT,
            { q -> q.copy(options = q.options.mapIndexed { i, o -> if (i == 2) o.copy(text = q.options[1].text) else o }) },
        ),
    }

    /**
     * A choice of two or more distinct injectors. Because [Code.TOO_FEW_OPTIONS] removes the option
     * slots the two duplicate injectors rely on, those are never selected together with it: the
     * generator either draws `TOO_FEW_OPTIONS` plus a subset of the duplicate-free injectors, or a
     * subset drawn from all injectors that excludes `TOO_FEW_OPTIONS`.
     */
    @Provide
    fun multiViolationScenarios(): Arbitrary<Scenario> {
        val duplicateInjectors = setOf(Injector.DUPLICATE_OPTION_ID, Injector.DUPLICATE_OPTION_TEXT)

        // Injectors that compose with a single-option question (no duplicate injectors).
        val tooFewCompatible = Injector.entries.filter {
            it != Injector.TOO_FEW_OPTIONS && it !in duplicateInjectors
        }

        // Scenarios that DO include TOO_FEW_OPTIONS: it plus >=1 compatible injector (total >= 2).
        val withTooFew: Arbitrary<Scenario> =
            subsetOfAtLeast(tooFewCompatible, min = 1)
                .map { chosen -> Scenario(listOf(Injector.TOO_FEW_OPTIONS) + chosen) }

        // Scenarios that do NOT include TOO_FEW_OPTIONS: >= 2 drawn from everything else.
        val withoutTooFew: Arbitrary<Scenario> =
            subsetOfAtLeast(Injector.entries.filter { it != Injector.TOO_FEW_OPTIONS }, min = 2)
                .map { chosen -> Scenario(chosen) }

        return Arbitraries.oneOf(withTooFew, withoutTooFew)
    }

    /**
     * A distinct subset of [pool] of size at least [min]. jqwik draws a set over the pool and keeps
     * only the draws with enough members; the result is ordered by the pool's declared order so the
     * resulting [Scenario] is deterministic for a given member set.
     */
    private fun subsetOfAtLeast(pool: List<Injector>, min: Int): Arbitrary<List<Injector>> =
        Arbitraries.subsetOf(pool)
            .filter { it.size >= min }
            .map { chosen -> pool.filter { it in chosen } }

    companion object {
        /**
         * A well-formed MULTIPLE_CHOICE question: non-blank stem, four options with distinct non-blank
         * ids and texts, exactly one correct. [QuestionStructure.validate] returns `Valid` for it, so
         * every reported violation in a scenario is attributable to an applied injector.
         */
        private fun validBase(): QuestionUnderReview =
            QuestionUnderReview(
                stem = "Which service runs code without provisioning servers?",
                format = QuestionFormat.MULTIPLE_CHOICE,
                options = listOf(
                    QuestionOption(id = "opt-0", text = "AWS Lambda", isCorrect = true),
                    QuestionOption(id = "opt-1", text = "Amazon EC2", isCorrect = false),
                    QuestionOption(id = "opt-2", text = "Amazon RDS", isCorrect = false),
                    QuestionOption(id = "opt-3", text = "Amazon VPC", isCorrect = false),
                ),
            )
    }
}
