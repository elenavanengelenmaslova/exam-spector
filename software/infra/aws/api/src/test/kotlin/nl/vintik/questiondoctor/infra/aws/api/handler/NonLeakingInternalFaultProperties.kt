package nl.vintik.questiondoctor.infra.aws.api.handler

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.questiondoctor.application.port.AiReviewPort
import nl.vintik.questiondoctor.application.usecase.ReviewQuestionUseCase
import nl.vintik.questiondoctor.domain.model.QuestionUnderReview
import nl.vintik.questiondoctor.domain.model.ReviewDimension
import nl.vintik.questiondoctor.infra.aws.api.dto.AnswerOptionDto
import nl.vintik.questiondoctor.infra.aws.api.dto.QuestionFormatDto
import nl.vintik.questiondoctor.infra.aws.api.dto.ReviewRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

/**
 * Property test for [ReviewHandler] non-leaking internal faults (design Property 16).
 *
 * Feature: submit-question-for-review, Property 16: Internal faults never leak detail. For any valid
 * request where the review use case (via [AiReviewPort]) throws an arbitrary exception — with messages
 * containing secret-looking tokens, class names, and stack-like text, and of varying exception types —
 * the handler responds `500` with the fixed generic envelope. The error message must NOT contain the
 * thrown exception's message, its class simple name, a stack-trace fragment, or any request payload
 * content (stem / option text).
 *
 * The [AiReviewPort] is a MockK mock that throws; Bedrock is never called (see testing-and-evals
 * steering). The mock is bound through Koin so the handler's constructor resolves a
 * [ReviewQuestionUseCase] backed by it — this also means `reviewModule`/`BedrockReviewAdapter` is never
 * constructed. `AI_REVIEW_ENABLED` is left at its default (absent => enabled, per the kill-switch gate)
 * so the kill switch does not short-circuit before the fault path is reached.
 *
 * Validates: Requirements 7.7, 9.3
 */
class NonLeakingInternalFaultProperties {

    @AfterEach
    fun tearDown() {
        // Koin is global process state shared with other tests — always leave a clean slate.
        if (GlobalContext.getOrNull() != null) {
            stopKoin()
        }
    }

    @Property(tries = 200)
    fun `an internal fault from the use case never leaks detail`(
        @ForAll("faults") fault: ThrownFault,
        @ForAll("payloads") payload: Payload,
    ) {
        val thrower = buildThrowingPort(fault)
        startKoinWith(thrower)

        try {
            val handler = ReviewHandler()
            val response = handler.handleRequest(payload.toRequestEvent(), lambdaContext())

            assertEquals(500, response.statusCode, "an internal fault must map to 500")

            val body = response.body
            assertTrue(body != null && body.isNotEmpty(), "500 must still carry an error body")

            // Uniform {"error": <non-empty string>} envelope (R9.1 reused by R9.3).
            val message = extractErrorMessage(body!!)
            assertTrue(message.isNotEmpty(), "the error message must be a non-empty string")

            // No internal detail: exception message, class name, or stack-like fragment (R9.3, R7.7).
            assertDoesNotLeak(message, fault.message, "the thrown exception message")
            assertDoesNotLeak(message, fault.classSimpleName, "the exception class simple name")
            assertFalse(
                message.contains(".kt:") || message.contains("\tat ") || message.contains("Exception:"),
                "the error message must not contain a stack-trace fragment, was: $message",
            )

            // No caller payload content (R7.7 — no partial report / echoed input).
            assertDoesNotLeak(message, payload.stem, "the request stem")
            payload.optionTexts.forEach { optionText ->
                assertDoesNotLeak(message, optionText, "an option text")
            }
        } finally {
            clearMocks(thrower)
        }
    }

    private fun assertDoesNotLeak(message: String, secret: String, description: String) {
        // Only meaningful substrings can leak; skip trivially-short tokens that could coincide with the
        // fixed generic message text.
        if (secret.length < MIN_LEAK_TOKEN_LENGTH) return
        assertFalse(
            message.contains(secret),
            "the error message must not contain $description (\"$secret\"), was: $message",
        )
    }

    private fun extractErrorMessage(body: String): String {
        val json = Json.parseToJsonElement(body) as JsonObject
        assertEquals(
            setOf("error"),
            json.keys,
            "the error envelope must have exactly one top-level key 'error', was: ${json.keys}",
        )
        return json.getValue("error").jsonPrimitive.content
    }

    private fun buildThrowingPort(fault: ThrownFault): AiReviewPort {
        val port = mockk<AiReviewPort>()
        coEvery { port.assess(any<ReviewDimension>(), any<QuestionUnderReview>()) } throws fault.toThrowable()
        return port
    }

    private fun startKoinWith(port: AiReviewPort) {
        // jqwik reuses the instance across tries while @AfterEach runs only once per @Property, so the
        // Koin global context may still be up from the previous try — reset it before each start.
        if (GlobalContext.getOrNull() != null) {
            stopKoin()
        }
        // Start Koin ourselves BEFORE constructing the handler so KoinBootstrap.init() is a no-op and
        // reviewModule/BedrockReviewAdapter are never wired. The use case resolves against the throwing
        // mock — the only external dependency the handler needs.
        startKoin {
            modules(
                module {
                    single<AiReviewPort> { port }
                    single { ReviewQuestionUseCase(aiReview = get()) }
                },
            )
        }
    }

    private fun Payload.toRequestEvent(): APIGatewayProxyRequestEvent {
        val options = optionTexts.mapIndexed { index, text ->
            AnswerOptionDto(id = "opt-$index", text = text, isCorrect = index == 0)
        }
        val request = ReviewRequest(
            stem = stem,
            options = options,
            format = QuestionFormatDto.SINGLE_ANSWER.name,
            examContext = null,
        )
        return APIGatewayProxyRequestEvent()
            .withHeaders(mapOf("Content-Type" to "application/json"))
            .withBody(Json.encodeToString(ReviewRequest.serializer(), request))
    }

    private fun lambdaContext(): Context = mockk(relaxed = true)

    // ---- Generators ---------------------------------------------------------------------------

    /** A thrown fault: an exception type plus a message laden with secret-looking / stack-like tokens. */
    data class ThrownFault(val kind: FaultKind, val message: String) {
        val classSimpleName: String get() = kind.simpleName

        fun toThrowable(): Throwable = kind.create(message)
    }

    enum class FaultKind(val simpleName: String, val create: (String) -> Throwable) {
        ILLEGAL_STATE("IllegalStateException", { IllegalStateException(it) }),
        RUNTIME("RuntimeException", { RuntimeException(it) }),
        ILLEGAL_ARGUMENT("IllegalArgumentException", { IllegalArgumentException(it) }),
        NULL_POINTER("NullPointerException", { NullPointerException(it) }),
        CUSTOM("BedrockModelFault", { BedrockModelFault(it) }),
    }

    /** A stand-in for a raw model/SDK error whose class name must not reach the caller. */
    class BedrockModelFault(message: String) : RuntimeException(message)

    /** A valid request payload whose stem/option text must never appear in the error body. */
    data class Payload(val stem: String, val optionTexts: List<String>)

    @Provide
    fun faults(): Arbitrary<ThrownFault> =
        Combinators.combine(
            Arbitraries.of(*FaultKind.entries.toTypedArray()),
            faultMessages(),
        ).`as` { kind, message -> ThrownFault(kind, message) }

    /** Messages designed to look dangerous: secrets, class names, file paths, stack-like text. */
    private fun faultMessages(): Arbitrary<String> {
        val sensitive = Arbitraries.of(
            "AWS_SECRET_ACCESS_KEY=wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
            "at nl.vintik.questiondoctor.infra.aws.review.BedrockReviewAdapter.assess(BedrockReviewAdapter.kt:42)",
            "software.amazon.awssdk.services.bedrockruntime.model.ValidationException: model id invalid",
            "NullPointerException: Cannot invoke \"String.length()\" because \"stem\" is null",
            "/var/task/nl/vintik/questiondoctor/secret-config.json not found",
            "ThrottlingException: Too many requests, token=sk-live-abcdef0123456789",
        )
        val freeform = Arbitraries.strings()
            .withCharRange('!', '~')
            .ofMinLength(8)
            .ofMaxLength(120)
        return Arbitraries.oneOf(sensitive, freeform)
    }

    @Provide
    fun payloads(): Arbitrary<Payload> =
        Combinators.combine(
            boundedText(1, 200),
            // Option texts must be DISTINCT so the question is structurally valid and the use case
            // reaches the throwing AiReviewPort (the internal-fault path under test). The review
            // engine's QuestionStructure.validate rejects duplicate option text before any port call,
            // which would otherwise short-circuit this property to a 400 instead of the 500 it asserts.
            boundedText(1, 100).list().ofMinSize(2).ofMaxSize(10).uniqueElements(),
        ).`as` { stem, optionTexts -> Payload(stem, optionTexts) }

    /** A trimmed-non-blank base string of [min]..[max] visible lowercase characters. */
    private fun boundedText(min: Int, max: Int): Arbitrary<String> =
        Arbitraries.strings().withCharRange('a', 'z').ofMinLength(min).ofMaxLength(max)

    private companion object {
        /** Tokens shorter than this can coincidentally collide with the fixed generic message. */
        const val MIN_LEAK_TOKEN_LENGTH = 4
    }
}
