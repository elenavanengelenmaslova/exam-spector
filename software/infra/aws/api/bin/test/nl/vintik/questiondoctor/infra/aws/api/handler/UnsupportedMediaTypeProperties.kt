package nl.vintik.questiondoctor.infra.aws.api.handler

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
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
import nl.vintik.questiondoctor.infra.aws.core.config.KillSwitchGate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

/**
 * Property test for unsupported-media-type rejection (design Property 17).
 *
 * Feature: submit-question-for-review, Property 17: Unsupported media type is rejected for any
 * non-JSON content type. The handler's first pipeline step reads `Content-Type` case-insensitively,
 * strips any `; charset=…` (or other) parameter, and compares the bare media type to
 * `application/json`. This property asserts both directions of that rule:
 *
 * - **Negative:** for any `Content-Type` whose media type is not `application/json` — including an
 *   absent header, an empty value, garbage, and other media types — the handler responds `415` with
 *   the uniform `{"error": <non-blank string>}` envelope and `Content-Type: application/json`, and the
 *   review port is never reached.
 * - **Positive:** `application/json` in any casing and with or without a `charset` (or other) parameter
 *   is NOT rejected at the media-type step — the response status is anything but `415` (here it reaches
 *   the review use case and returns `200`).
 *
 * The [AiReviewPort] is bound to a MockK mock via Koin, so the positive cases proceed past the
 * media-type step without ever constructing the Bedrock adapter — no Bedrock call is reachable (see
 * testing-and-evals steering). [KillSwitchGate] is stubbed to enabled so the kill switch never
 * short-circuits ahead of the parse/review steps the positive cases need to reach. Lifecycle follows
 * the per-try Koin start/stop + `mockkObject` pattern used by the sibling handler property tests, so
 * no global Koin/mockk state leaks between tries.
 *
 * Validates: Requirements 1.2
 */
class UnsupportedMediaTypeProperties {

    private val json = Json

    private lateinit var aiReviewPort: AiReviewPort
    private lateinit var handler: ReviewHandler

    private val lambdaContext: Context = mockk(relaxed = true)

    @BeforeTry
    fun setUp() {
        // jqwik reuses the instance across tries, so the global Koin context may still be up from a
        // prior try — reset before each start.
        if (GlobalContext.getOrNull() != null) {
            stopKoin()
        }
        aiReviewPort = mockk(relaxed = true)
        // A harmless stub assessment so positive (application/json) cases flow through to a 200 rather
        // than failing downstream; Bedrock is never touched because the real adapter is never built.
        coEvery { aiReviewPort.assess(any(), any()) } answers {
            Assessment(
                dimension = firstArg<ReviewDimension>(),
                verdict = Verdict.PASS,
                explanation = "stub",
                evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE,
            )
        }
        // Start Koin before constructing the handler so KoinBootstrap.init() is a no-op and the real
        // reviewModule/BedrockReviewAdapter is never wired.
        startKoin {
            modules(
                module {
                    single { aiReviewPort }
                    single { ReviewQuestionUseCase(aiReview = get()) }
                },
            )
        }

        // Enabling kill switch so the pipeline proceeds past the kill-switch step for positive cases.
        mockkObject(KillSwitchGate)
        every { KillSwitchGate.aiReviewEnabled() } returns true

        handler = ReviewHandler()
    }

    @AfterTry
    fun tearDown() {
        unmockkObject(KillSwitchGate)
        if (GlobalContext.getOrNull() != null) {
            stopKoin()
        }
    }

    @Property(tries = 200)
    fun `any non-JSON content type is rejected with 415 and the error envelope`(
        @ForAll("nonJsonContentTypes") contentType: String?,
    ) {
        val response = handler.handleRequest(requestWith(contentType), lambdaContext)

        assertEquals(
            HTTP_UNSUPPORTED_MEDIA_TYPE,
            response.statusCode,
            "a non-JSON Content-Type <$contentType> must be rejected with 415",
        )

        // application/json content type on the error response itself.
        val responseContentType = response.headers
            ?.entries
            ?.firstOrNull { it.key.equals(CONTENT_TYPE_HEADER, ignoreCase = true) }
            ?.value
        assertEquals(
            JSON_MEDIA_TYPE,
            responseContentType,
            "the 415 response must declare Content-Type: application/json",
        )

        // Uniform {"error": <non-blank string>} envelope.
        val body = response.body
        assertTrue(!body.isNullOrEmpty(), "the 415 response must carry an error body")
        val parsed = json.parseToJsonElement(body!!) as? JsonObject
            ?: error("the error body must be a JSON object, was: $body")
        assertEquals(setOf("error"), parsed.keys, "the body must have exactly one top-level key: error")
        val error = parsed["error"] as? JsonPrimitive
            ?: error("the error value must be a JSON string primitive")
        assertTrue(error.isString && error.content.isNotBlank(), "the error must be a non-blank string")
    }

    @Property(tries = 200)
    fun `an application json content type in any casing with or without parameters is not rejected at the media-type step`(
        @ForAll("jsonContentTypes") contentType: String,
    ) {
        val response = handler.handleRequest(requestWith(contentType), lambdaContext)

        // The media-type step must NOT reject it. The positive body is valid and the kill switch is on,
        // so the request flows through to a 200 — in any case the status is never 415.
        assertNotEquals(
            HTTP_UNSUPPORTED_MEDIA_TYPE,
            response.statusCode,
            "application/json (<$contentType>) must not be rejected at the media-type step",
        )
        assertEquals(
            HTTP_OK,
            response.statusCode,
            "a valid application/json request should flow through to 200, got ${response.statusCode}",
        )
    }

    private fun requestWith(contentType: String?): APIGatewayProxyRequestEvent {
        val event = APIGatewayProxyRequestEvent().withBody(VALID_BODY)
        return if (contentType == null) {
            // Absent Content-Type header entirely — an empty header map.
            event.withHeaders(emptyMap())
        } else {
            event.withHeaders(mapOf("Content-Type" to contentType))
        }
    }

    // ---- Generators ---------------------------------------------------------------------------

    /**
     * Content types whose bare media type is NOT `application/json`: an absent header (`null`), an
     * empty/blank value, unrelated media types (with and without parameters), and `application/json`
     * look-alikes that differ in the bare media type (e.g. `application/jsonx`, `application/json-patch`).
     */
    @Provide
    fun nonJsonContentTypes(): Arbitrary<String?> {
        val fixed = Arbitraries.of<String?>(
            null,
            "",
            "   ",
            "text/plain",
            "text/plain; charset=utf-8",
            "application/xml",
            "application/xml; charset=utf-8",
            "text/html",
            "text/html; charset=utf-8",
            "application/x-www-form-urlencoded",
            "multipart/form-data; boundary=something",
            "application/octet-stream",
            "application/jsonx",
            "application/json-patch+json",
            "application/ld+json",
            "xapplication/json",
            "json",
            "*/*",
        )
        // Broaden the space with arbitrary subtypes that are never exactly "json".
        val arbitraryTypes: Arbitrary<String?> = Combinators.combine(
            Arbitraries.of("application", "text", "image", "audio", "video", "font"),
            Arbitraries.strings().withCharRange('a', 'z').ofMinLength(1).ofMaxLength(12)
                .filter { it != "json" },
        ).`as` { type, subtype -> "$type/$subtype" }
        return Arbitraries.oneOf(fixed, arbitraryTypes)
    }

    /**
     * `application/json` variants that must all pass the media-type step: any casing, optional
     * surrounding whitespace, and an optional trailing parameter such as `; charset=…`.
     */
    @Provide
    fun jsonContentTypes(): Arbitrary<String> {
        val base = Arbitraries.of(
            "application/json",
            "APPLICATION/JSON",
            "Application/Json",
            "aPPlICaTioN/jSoN",
        )
        val parameter = Arbitraries.of(
            "",
            "; charset=utf-8",
            ";charset=UTF-8",
            "; charset=utf-16",
            " ; charset=iso-8859-1",
            "; boundary=irrelevant",
        )
        val leadingSpace = Arbitraries.of("", " ", "  ")
        return Combinators.combine(leadingSpace, base, parameter)
            .`as` { lead, mediaType, param -> "$lead$mediaType$param" }
    }

    private companion object {
        const val HTTP_OK = 200
        const val HTTP_UNSUPPORTED_MEDIA_TYPE = 415

        const val CONTENT_TYPE_HEADER = "Content-Type"
        const val JSON_MEDIA_TYPE = "application/json"

        /** A body that parses and validates, so positive media-type cases flow through to a 200. */
        const val VALID_BODY: String = """
            {
              "stem": "Which AWS service runs code without provisioning servers?",
              "format": "SINGLE_ANSWER",
              "options": [
                {"id": "a", "text": "AWS Lambda", "isCorrect": true},
                {"id": "b", "text": "Amazon EC2", "isCorrect": false}
              ]
            }
        """
    }
}
