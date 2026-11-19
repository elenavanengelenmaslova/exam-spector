package nl.vintik.questiondoctor.application.usecase

import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.questiondoctor.application.port.AiReviewPort
import nl.vintik.questiondoctor.domain.model.QuestionFormat
import nl.vintik.questiondoctor.domain.model.QuestionOption
import nl.vintik.questiondoctor.domain.model.QuestionUnderReview
import nl.vintik.questiondoctor.domain.rule.StructuralViolation.Code
import org.junit.jupiter.api.Assertions.assertInstanceOf

/**
 * Property 3 for [ReviewQuestionUseCase.execute]: **zero Bedrock calls on structural rejection.**
 *
 * For any structurally invalid question, the use case must short-circuit on the deterministic
 * validator and return [ReviewOutcome.StructurallyRejected] while making **zero** [AiReviewPort]
 * calls — hence zero Bedrock calls (Req 1.1, 1.11, 1.12). The validator runs in Kotlin before any
 * model call, so an invalid submission never reaches the AI port.
 *
 * ## Strategy
 *
 * The AI port is a MockK mock that records invocations. If `execute` ever called `assess`, the mock
 * would return a relaxed stub, but the property asserts it is **never** called — so no realistic
 * return value is needed. Structurally invalid questions are produced by applying one or more
 * independent **violation injectors** to a known-valid base (the same composition approach proven in
 * the domain's `AllViolationsReportedPropertyTest`): every generated question breaks at least one
 * invariant, so the validator returns `Invalid` and the use case must short-circuit.
 *
 * The injectors are mutually independent on a four-option base; the single real coupling — the
 * duplicate injectors need at least two option slots that [Code.TOO_FEW_OPTIONS] removes — is handled
 * by never combining `TOO_FEW_OPTIONS` with a duplicate injector (identical to the domain test).
 *
 * `execute` is a `suspend` function, so it runs inside [runTest]. No Bedrock is called in this test —
 * the port is mocked and the invalid path never reaches it (see testing-and-evals steering).
 *
 * Validates: Requirements 1.1, 1.11, 1.12
 */
class ZeroBedrockCallsOnRejectionPropertyTest {

    @Property(tries = 200)
    fun `a structurally invalid question is rejected with zero AiReviewPort calls`(
        @ForAll("invalidQuestions") question: QuestionUnderReview,
    ) = runTest {
        // Relaxed so a stray call would NOT throw before the verify — the verify is what proves the
        // property. A recording MockK mock makes "never invoked" directly assertable.
        val aiReview = mockk<AiReviewPort>(relaxed = true)
        val useCase = ReviewQuestionUseCase(aiReview)

        val outcome = useCase.execute(question)

        assertInstanceOf(
            ReviewOutcome.StructurallyRejected::class.java,
            outcome,
            "a structurally invalid question must short-circuit to StructurallyRejected",
        )
        // The core property: the AI port — and therefore Bedrock — is never reached (Req 1.1, 1.11).
        coVerify(exactly = 0) { aiReview.assess(any(), any()) }
    }

    /**
     * A choice of one or more distinct injectors applied to the valid base. Every scenario breaks at
     * least one invariant, so the built question is always structurally invalid.
     */
    data class Scenario(val injectors: List<Injector>) {
        fun build(): QuestionUnderReview = injectors.fold(validBase()) { q, injector -> injector.apply(q) }
    }

    /** One transform that breaks a single structural invariant. */
    enum class Injector(val apply: (QuestionUnderReview) -> QuestionUnderReview) {
        /** Blank the stem (Req 1.2). */
        STEM_BLANK({ it.copy(stem = "   ") }),

        /** Keep a single option so the count drops below the minimum (Req 1.3). */
        TOO_FEW_OPTIONS({ it.copy(options = it.options.take(1)) }),

        /** Leave a MULTIPLE_CHOICE question with zero correct options (Req 1.4). */
        MULTIPLE_CHOICE_NOT_ONE_CORRECT(
            { q -> q.copy(options = q.options.mapIndexed { i, o -> if (i == 0) o.copy(isCorrect = false) else o }) },
        ),

        /** Blank the first option's id (Req 1.6). */
        OPTION_ID_BLANK(
            { q -> q.copy(options = q.options.mapIndexed { i, o -> if (i == 0) o.copy(id = " ") else o }) },
        ),

        /** Collide the third option's id with the second option's id (Req 1.7). */
        DUPLICATE_OPTION_ID(
            { q -> q.copy(options = q.options.mapIndexed { i, o -> if (i == 2) o.copy(id = q.options[1].id) else o }) },
        ),

        /** Blank the first option's text (Req 1.8). */
        OPTION_TEXT_BLANK(
            { q -> q.copy(options = q.options.mapIndexed { i, o -> if (i == 0) o.copy(text = "\t") else o }) },
        ),

        /** Collide the third option's text with the second option's text (Req 1.9). */
        DUPLICATE_OPTION_TEXT(
            { q -> q.copy(options = q.options.mapIndexed { i, o -> if (i == 2) o.copy(text = q.options[1].text) else o }) },
        ),
    }

    @Provide
    fun invalidQuestions(): Arbitrary<QuestionUnderReview> = invalidScenarios().map { it.build() }

    /**
     * One or more distinct injectors. `TOO_FEW_OPTIONS` is never combined with a duplicate injector,
     * since removing option slots would leave the duplicate injector nothing to collide. Every
     * scenario carries at least one injector, so the built question is always invalid.
     */
    @Provide
    fun invalidScenarios(): Arbitrary<Scenario> {
        val duplicateInjectors = setOf(Injector.DUPLICATE_OPTION_ID, Injector.DUPLICATE_OPTION_TEXT)
        val tooFewCompatible = Injector.entries.filter {
            it != Injector.TOO_FEW_OPTIONS && it !in duplicateInjectors
        }

        // Scenarios that include TOO_FEW_OPTIONS plus zero or more duplicate-free injectors.
        val withTooFew: Arbitrary<Scenario> =
            subset(tooFewCompatible).map { chosen -> Scenario(listOf(Injector.TOO_FEW_OPTIONS) + chosen) }

        // Scenarios that exclude TOO_FEW_OPTIONS: at least one drawn from everything else.
        val withoutTooFew: Arbitrary<Scenario> =
            subsetOfAtLeast(Injector.entries.filter { it != Injector.TOO_FEW_OPTIONS }, min = 1)
                .map { chosen -> Scenario(chosen) }

        return Arbitraries.oneOf(withTooFew, withoutTooFew)
    }

    /** A distinct subset of [pool] of any size, ordered by the pool's declared order. */
    private fun subset(pool: List<Injector>): Arbitrary<List<Injector>> =
        Arbitraries.subsetOf(pool).map { chosen -> pool.filter { it in chosen } }

    /** A distinct subset of [pool] of size at least [min], ordered by the pool's declared order. */
    private fun subsetOfAtLeast(pool: List<Injector>, min: Int): Arbitrary<List<Injector>> =
        Arbitraries.subsetOf(pool).filter { it.size >= min }.map { chosen -> pool.filter { it in chosen } }

    companion object {
        /**
         * A well-formed MULTIPLE_CHOICE question: non-blank stem, four options with distinct non-blank
         * ids and texts, exactly one correct. The validator returns `Valid` for it, so every scenario's
         * invalidity is attributable to an applied injector.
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
