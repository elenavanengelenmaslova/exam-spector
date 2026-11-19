package nl.vintik.questiondoctor.infra.aws.api.handler

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.lifecycle.AfterProperty
import net.jqwik.api.lifecycle.BeforeProperty
import nl.vintik.questiondoctor.application.port.AiReviewPort
import nl.vintik.questiondoctor.application.usecase.ReviewQuestionUseCase
import nl.vintik.questiondoctor.infra.aws.api.dto.ErrorResponse
import nl.vintik.questiondoctor.infra.aws.api.dto.ReviewRequest
import nl.vintik.questiondoctor.infra.aws.api.serialization.reviewJson
import nl.vintik.questiondoctor.infra.aws.api.validation.ReviewRequestValidator
import nl.vintik.questiondoctor.infra.aws.core.config.Environment
import org.junit.jupiter.api.Assertions.assertEquals
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

/**
 * Property test for the handler's parse-before-validate short-circuit (design Property 14).
 *
 * Feature: submit-question-for-review, Property 14: Parse failure short-circuits before validation.
 * For any request body that is not well-formed `Review_Request` JSON, the handler returns the `400`
 * parse-error envelope and the [ReviewRequestValidator] is invoked zero times.
 *
 * The media-type and kill-switch gates sit ahead of the parse step in the pipeline, so to isolate the
 * parse step every request here carries `Content-Type: application/json` and `AI_REVIEW_ENABLED` is
 * stubbed to the enabling literal `"true"` (via [Environment], the same seam the kill-switch tests
 * use — process env vars cannot be set thread-safely from a JVM test). The validator is a spy via
 * `mockkObject(ReviewRequestValidator)`; the handler calls it as `ReviewRequestValidator.validate(...)`,
 * so the object mock intercepts it and `verify(exactly = 0)` proves the parse failure short-circuited.
 *
 * Koin is started with a test module that binds a **mocked** [AiReviewPort], so the handler's
 * constructor-time `getKoin().get<ReviewQuestionUseCase>()` resolves without the Bedrock adapter and no
 * Bedrock call is ever reachable (see testing-and-evals steering). The use case is never reached on a
 * parse failure in any case, but the mocked port guarantees it even if the pipeline regressed.
 *
 * Validates: Requirements 1.3, 1.7, 9.2
 */
class ParseBeforeValidateProperties {

    private val lambdaContext: Context = mockk(relaxed = true)
    private lateinit var handler: ReviewHandler

    @BeforeProperty
    fun setUp() {
        // Enabling kill switch so the pipeline reaches the parse step rather than short-circuiting 503.
        mockkObject(Environment)
        every { Environment.rawAiReviewEnabled } returns "true"

        // Spy the validator object so invocations can be counted without changing its behaviour.
        mockkObject(ReviewRequestValidator)

        // Start Koin with a mocked AiReviewPort so the use case resolves with no Bedrock on the graph.
        // Starting it before the handler means KoinBootstrap.init() (idempotent) is a no-op.
        stopKoinIfRunning()
        startKoin {
            modules(
                module {
                    single<AiReviewPort> { mockk(relaxed = true) }
                    single { ReviewQuestionUseCase(aiReview = get()) }
                },
            )
        }

        handler = ReviewHandler()
    }

    @AfterProperty
    fun tearDown() {
        clearMocks(ReviewRequestValidator)
        unmockkObject(ReviewRequestValidator, Environment)
        stopKoinIfRunning()
    }

    /**
     * For any malformed body, the handler returns the 400 parse-error envelope and the validator is
     * never called.
     */
    @Property(tries = 200)
    fun `a malformed body yields 400 parse error and never calls the validator`(
        @ForAll("malformedBodies") body: String,
    ) {
        // Guard: the generator must only produce bodies that genuinely fail to decode into a
        // ReviewRequest. If one ever parses, the property is vacuous — fail loudly instead.
        val decodes = runCatching { reviewJson.decodeFromString<ReviewRequest>(body) }.isSuccess
        assertEquals(false, decodes, "generator produced a body that parses as ReviewRequest: <$body>")

        val response = handler.handleRequest(jsonRequest(body), lambdaContext)

        assertEquals(400, response.statusCode, "a malformed body must be a 400 parse error")
        val error = reviewJson.decodeFromString<ErrorResponse>(response.body)
        assertEquals(PARSE_ERROR_MESSAGE, error.error, "the 400 must be the parse-error message")

        verify(exactly = 0) { ReviewRequestValidator.validate(any()) }

        // Reset the spy's recorded calls between iterations so each @Property try is independent.
        clearMocks(ReviewRequestValidator)
    }

    private fun jsonRequest(body: String): APIGatewayProxyRequestEvent =
        APIGatewayProxyRequestEvent()
            .withHttpMethod("POST")
            .withHeaders(mapOf("Content-Type" to "application/json"))
            .withBody(body)

    private fun stopKoinIfRunning() {
        if (GlobalContext.getOrNull() != null) {
            stopKoin()
        }
    }

    // ---- Generators ---------------------------------------------------------------------------

    /**
     * Bodies that are not well-formed `ReviewRequest` JSON, across the three malformed classes the
     * design calls out: truncated/invalid-token JSON, valid JSON of a non-object top-level type (which
     * cannot decode into the object-shaped `ReviewRequest`), and empty/blank input.
     *
     * Note: an *object* with missing or unknown keys parses fine (every DTO field is nullable with a
     * default and `ignoreUnknownKeys = true`), so such bodies are deliberately excluded — they are
     * validation concerns, not parse concerns.
     */
    @Provide
    fun malformedBodies(): Arbitrary<String> =
        Arbitraries.oneOf(
            syntacticallyInvalidJson(),
            nonObjectJson(),
            emptyOrBlank(),
        )

    /** JSON that does not parse at all: unbalanced structure, bare words, trailing garbage. */
    private fun syntacticallyInvalidJson(): Arbitrary<String> =
        Arbitraries.of(
            "{",
            "}",
            "{\"stem\":",
            "{\"stem\": \"hi\"",
            "{\"stem\": \"hi\",}",
            "{stem: \"hi\"}",
            "{\"stem\" \"hi\"}",
            "{\"options\": [}",
            "[",
            "not json at all",
            "tru",
            "nul",
            "{} trailing",
            "{\"a\": 1} {\"b\": 2}",
            "'single quoted'",
            "{\"stem\": 'hi'}",
            "{\"format\": SINGLE_ANSWER}",
            "\"unterminated",
            "{\"examContext\": {",
        )

    /** Well-formed JSON whose top-level value is not an object, so it cannot become a ReviewRequest. */
    private fun nonObjectJson(): Arbitrary<String> {
        val literals = Arbitraries.of(
            "null",
            "true",
            "false",
            "42",
            "-7",
            "3.14",
            "\"a plain string\"",
            "[]",
            "[1, 2, 3]",
            "[\"stem\", \"options\"]",
        )
        // Also generate arbitrary JSON arrays of integers to broaden the non-object space.
        val intArrays: Arbitrary<String> = Arbitraries.integers()
            .list()
            .ofMinSize(0)
            .ofMaxSize(6)
            .map { ints -> ints.joinToString(prefix = "[", postfix = "]") }
        return Arbitraries.oneOf(literals, intArrays)
    }

    /** Empty or whitespace-only bodies, which the handler also treats as unparseable (R9.2). */
    private fun emptyOrBlank(): Arbitrary<String> =
        Arbitraries.of("", " ", "   ", "\t", "\n", " \n\t ")

    private companion object {
        /** Mirrors `ReviewHandler.PARSE_ERROR_MESSAGE`; asserted to confirm the parse (not validation) path. */
        const val PARSE_ERROR_MESSAGE = "The request body is not valid JSON."
    }
}
