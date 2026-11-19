package nl.vintik.questiondoctor.infra.aws.api.handler

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.serialization.encodeToString
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Assume
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.lifecycle.AfterTry
import net.jqwik.api.lifecycle.BeforeTry
import nl.vintik.questiondoctor.application.port.AiReviewPort
import nl.vintik.questiondoctor.application.usecase.ReviewQuestionUseCase
import nl.vintik.questiondoctor.domain.model.Assessment
import nl.vintik.questiondoctor.domain.model.EvidenceBasis
import nl.vintik.questiondoctor.domain.model.ReviewDimension
import nl.vintik.questiondoctor.domain.model.Verdict
import nl.vintik.questiondoctor.infra.aws.api.dto.AnswerOptionDto
import nl.vintik.questiondoctor.infra.aws.api.dto.ExamContextDto
import nl.vintik.questiondoctor.infra.aws.api.dto.QuestionFormatDto
import nl.vintik.questiondoctor.infra.aws.api.dto.ReviewRequest
import nl.vintik.questiondoctor.infra.aws.api.serialization.reviewJson
import nl.vintik.questiondoctor.infra.aws.core.config.KillSwitchGate
import org.junit.jupiter.api.Assertions.assertEquals
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

/**
 * Property test for [ReviewHandler] — design Property 13: validation always precedes review invocation.
 *
 * Feature: submit-question-for-review. For any request that reaches the handler with AI review enabled,
 * a well-formed JSON body, and a `application/json` content type, but that fails server-side validation
 * (a field-bound, format, or correct-count violation), the handler responds `400` and the [AiReviewPort]
 * is invoked **zero** times (R10.4 — validate before invoking; R10.5 — a validation failure returns 400
 * without invoking the review). Conversely, a request that passes validation does invoke the port, which
 * demonstrates the test's negative check is not vacuous: the port *would* have fired had validation
 * passed.
 *
 * No Bedrock call ever happens: the [AiReviewPort] is a MockK mock bound into the Koin graph before the
 * handler is constructed, so the handler resolves the mock-backed [ReviewQuestionUseCase] and
 * `KoinBootstrap.init()` (idempotent) is a no-op that never builds the real Bedrock adapter. See the
 * testing-and-evals steering.
 *
 * Validates: Requirements 10.4, 10.5
 */
class ValidationPrecedesReviewProperties {

    private val context: Context = mockk(relaxed = true)

    private lateinit var aiReview: AiReviewPort
    private lateinit var handler: ReviewHandler

    /**
     * Each try starts a fresh Koin graph binding a fresh mocked [AiReviewPort] (so the invocation count
     * is per-try) and constructs the handler against it. Because Koin is already started, the handler's
     * `KoinBootstrap.init()` is a no-op and the real Bedrock adapter is never built. The mock returns a
     * harmless assessment for any dimension, so a *valid* request can complete end-to-end without Bedrock.
     */
    @BeforeTry
    fun setUp() {
        if (GlobalContext.getOrNull() != null) {
            stopKoin()
        }
        aiReview = mockk(relaxed = true)
        coEvery { aiReview.assess(any(), any()) } answers {
            Assessment(
                dimension = firstArg<ReviewDimension>(),
                verdict = Verdict.PASS,
                explanation = "stub",
                evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE,
            )
        }
        startKoin {
            modules(
                module {
                    single { aiReview }
                    single { ReviewQuestionUseCase(aiReview = get()) }
                },
            )
        }
        handler = ReviewHandler()
    }

    @AfterTry
    fun tearDown() {
        if (GlobalContext.getOrNull() != null) {
            stopKoin()
        }
    }

    /**
     * Rejection half: a request that fails validation returns `400` and invokes the port zero times.
     *
     * The precondition `assumeThat(AI review enabled)` keeps the test honest if the build environment
     * ever sets `AI_REVIEW_ENABLED` to a disabling value — in the normal build it is absent, so the
     * gate is enabled and the request reaches the validator rather than short-circuiting at `503`.
     */
    @Property(tries = 200)
    fun `an invalid request returns 400 and never invokes the review port`(
        @ForAll("invalidRequests") request: ReviewRequest,
    ) {
        Assume.that(KillSwitchGate.aiReviewEnabled())

        val response = handler.handleRequest(jsonEvent(request), context)

        assertEquals(400, response.statusCode, "an invalid request must be rejected with 400")
        coVerify(exactly = 0) { aiReview.assess(any(), any()) }
    }

    /**
     * Acceptance half (non-vacuity): a request that passes validation returns `200` and *does* invoke
     * the port. Without this half, the zero-invocation check above could pass simply because the port
     * is never wired to fire; this proves validation is the gate, not a dead port.
     */
    @Property(tries = 200)
    fun `a valid request invokes the review port`(
        @ForAll("validRequests") request: ReviewRequest,
    ) {
        Assume.that(KillSwitchGate.aiReviewEnabled())

        val response = handler.handleRequest(jsonEvent(request), context)

        assertEquals(200, response.statusCode, "a valid request must succeed with 200")
        coVerify(atLeast = 1) { aiReview.assess(any(), any()) }
    }

    // ---- Event construction -------------------------------------------------------------------

    /** A well-formed `application/json` POST event carrying [request] serialized with the shared config. */
    private fun jsonEvent(request: ReviewRequest): APIGatewayProxyRequestEvent =
        APIGatewayProxyRequestEvent()
            .withHeaders(mapOf("Content-Type" to "application/json"))
            .withBody(reviewJson.encodeToString(request))

    // ---- Generators ---------------------------------------------------------------------------

    /**
     * Valid requests: a recognised format, an in-bounds non-blank stem, 2..10 options with unique ids
     * and valid text, the correct count for the format, and no exam context. These pass validation and
     * therefore reach the review port.
     */
    @Provide
    fun validRequests(): Arbitrary<ReviewRequest> =
        Arbitraries.of(*QuestionFormatDto.entries.toTypedArray()).flatMap { format ->
            Combinators.combine(
                boundedText(1, 200),
                Arbitraries.integers().between(3, 10),
            ).`as` { stem, optionCount ->
                val correctCount = when (format) {
                    QuestionFormatDto.SINGLE_ANSWER -> 1
                    QuestionFormatDto.MULTIPLE_ANSWER -> 2
                }
                val options = (0 until optionCount).map { index ->
                    AnswerOptionDto(
                        id = "opt-$index",
                        text = "Option $index text",
                        isCorrect = index < correctCount,
                    )
                }
                ReviewRequest(stem = stem, options = options, format = format.name, examContext = null)
            }
        }

    /**
     * Invalid-but-well-formed requests: each starts from a valid request and breaks exactly one
     * server-side rule — stem, option count, option id/text, correct count, format value, or an exam
     * context field — so the body still parses but validation fails. All content is model-friendly
     * JSON; none of these is a parse failure (that is Property 14's concern).
     */
    @Provide
    fun invalidRequests(): Arbitrary<ReviewRequest> =
        Combinators.combine(validRequests(), invalidMutator()).`as` { base, mutate -> mutate(base) }

    private fun invalidMutator(): Arbitrary<(ReviewRequest) -> ReviewRequest> =
        Arbitraries.of(
            // Stem absent / blank / too long.
            Mutator { it.copy(stem = null) },
            Mutator { it.copy(stem = "   ") },
            Mutator { it.copy(stem = "a".repeat(4001)) },
            // Format missing / unrecognised.
            Mutator { it.copy(format = null) },
            Mutator { it.copy(format = "TRUE_FALSE") },
            // Option count out of bounds.
            Mutator { it.copy(options = null) },
            Mutator { it.copy(options = singleCorrect(1)) }, // too few
            Mutator { it.copy(options = singleCorrect(11)) }, // too many
            // Duplicate option id after trim.
            Mutator {
                it.copy(
                    format = QuestionFormatDto.SINGLE_ANSWER.name,
                    options = listOf(
                        AnswerOptionDto(id = "dup", text = "a", isCorrect = true),
                        AnswerOptionDto(id = " dup ", text = "b", isCorrect = false),
                    ),
                )
            },
            // Blank / too-long option id and text.
            Mutator { it.mutateFirstOption { opt -> opt.copy(id = "   ") } },
            Mutator { it.mutateFirstOption { opt -> opt.copy(id = "x".repeat(65)) } },
            Mutator { it.mutateFirstOption { opt -> opt.copy(text = "   ") } },
            Mutator { it.mutateFirstOption { opt -> opt.copy(text = "x".repeat(2001)) } },
            // Wrong correct-answer count per format.
            Mutator { it.copy(format = QuestionFormatDto.SINGLE_ANSWER.name, options = singleCorrect(3).withAllCorrect()) },
            Mutator { it.copy(format = QuestionFormatDto.MULTIPLE_ANSWER.name, options = singleCorrect(4)) }, // only 1 correct
            // Exam context field out of bounds / invalid difficulty.
            Mutator { it.copy(examContext = ExamContextDto(examName = "x".repeat(201))) },
            Mutator { it.copy(examContext = ExamContextDto(targetDifficulty = "LEGENDARY")) },
        ).map { it.fn }

    /** A SINGLE_ANSWER-shaped option list of [count] options with exactly one correct and unique ids. */
    private fun singleCorrect(count: Int): List<AnswerOptionDto> =
        (0 until count).map { i ->
            AnswerOptionDto(id = "opt-$i", text = "Option $i", isCorrect = i == 0)
        }

    /** Marks every option correct — turns a SINGLE_ANSWER list into a too-many-correct violation. */
    private fun List<AnswerOptionDto>.withAllCorrect(): List<AnswerOptionDto> =
        map { it.copy(isCorrect = true) }

    private fun ReviewRequest.mutateFirstOption(
        change: (AnswerOptionDto) -> AnswerOptionDto,
    ): ReviewRequest {
        val base = singleCorrect(2)
        val mutated = listOf(change(base.first())) + base.drop(1)
        return copy(format = QuestionFormatDto.SINGLE_ANSWER.name, options = mutated)
    }

    private fun boundedText(min: Int, max: Int): Arbitrary<String> =
        Arbitraries.strings().withCharRange('a', 'z').ofMinLength(min).ofMaxLength(max)

    /** Wrapper so a lambda can sit in a jqwik `Arbitraries.of(...)` set without SAM ambiguity. */
    private class Mutator(val fn: (ReviewRequest) -> ReviewRequest)
}
