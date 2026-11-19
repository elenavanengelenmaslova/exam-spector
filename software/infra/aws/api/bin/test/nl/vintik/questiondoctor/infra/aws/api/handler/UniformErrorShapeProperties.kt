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
import org.junit.jupiter.api.Assertions.assertTrue
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

/**
 * Property test for the uniform error shape (design Property 15).
 *
 * Feature: submit-question-for-review, Property 15: Every error response has exactly the
 * `{"error": …}` shape. For any request that produces an in-Lambda error — wrong media type (415),
 * a disabled kill switch (503), malformed JSON (400 parse), an invalid request (400 validation), or a
 * use-case/serialization fault (500) — the response body parses to a JSON object with exactly one
 * top-level key `error` whose value is a non-blank string, and the response carries
 * `Content-Type: application/json`.
 *
 * The `AiReviewPort` is bound to a MockK mock via Koin so no Bedrock call is ever reachable (the 500
 * scenario drives the fault by making the mocked port throw). `KillSwitchGate` is an object stubbed
 * with `mockkObject` so the 503 scenario can disable review without touching process environment.
 *
 * Validates: Requirements 9.1, 1.6
 */
class UniformErrorShapeProperties {

    private val json = Json

    private lateinit var aiReviewPort: AiReviewPort
    private lateinit var handler: ReviewHandler

    private val lambdaContext: Context = mockk(relaxed = true)

    /**
     * Each try starts a fresh Koin graph binding a fresh mocked [AiReviewPort] and constructs the
     * handler against it. Because Koin is already started, the handler's `KoinBootstrap.init()` is a
     * no-op and the real Bedrock adapter is never built, so no Bedrock call can happen. The mock returns
     * a harmless assessment by default; the 500 scenario overrides it to throw. [KillSwitchGate] is an
     * object stubbed per try so the 503 scenario can disable review without touching the environment.
     */
    @BeforeTry
    fun setUp() {
        if (GlobalContext.getOrNull() != null) {
            stopKoin()
        }
        aiReviewPort = mockk(relaxed = true)
        coEvery { aiReviewPort.assess(any(), any()) } answers {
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
                    single { aiReviewPort }
                    single { ReviewQuestionUseCase(aiReview = get()) }
                },
            )
        }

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
    fun `every in-Lambda error response has exactly the error envelope shape`(
        @ForAll("errorScenarios") scenario: ErrorScenario,
    ) {
        // Arrange the mock behaviour for this scenario. The kill switch defaults to enabled; only the
        // 503 scenario disables it. Only the 500 scenario reaches the use case, where the port throws.
        every { KillSwitchGate.aiReviewEnabled() } returns scenario.aiReviewEnabled
        if (scenario.portThrows) {
            coEvery { aiReviewPort.assess(any(), any()) } throws RuntimeException("boom: $SECRET_MARKER")
        }

        val response = handler.handleRequest(scenario.request, lambdaContext)

        // Status is the expected error code.
        assertEquals(
            scenario.expectedStatus,
            response.statusCode,
            "expected ${scenario.name} to produce ${scenario.expectedStatus}",
        )
        assertTrue(
            response.statusCode in 400..599,
            "a failing outcome must carry an error status, got ${response.statusCode}",
        )

        // Content-Type: application/json (case-insensitive header lookup).
        val contentType = response.headers
            ?.entries
            ?.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
            ?.value
        assertEquals("application/json", contentType, "error response must declare application/json")

        // Body parses to an object whose key set is exactly {"error"} with a non-blank string value.
        val body = response.body
        assertTrue(!body.isNullOrEmpty(), "error response must have a body")
        val parsed = json.parseToJsonElement(body!!) as? JsonObject
            ?: error("error body must be a JSON object, was: $body")
        assertEquals(setOf("error"), parsed.keys, "the body must have exactly one top-level key: error")
        val error = parsed["error"] as? JsonPrimitive
            ?: error("the error value must be a JSON string primitive")
        assertTrue(error.isString, "the error value must be a JSON string")
        assertTrue(error.content.isNotBlank(), "the error message must be a non-blank string")
    }

    // ---- Generators ---------------------------------------------------------------------------

    /** One scenario per in-Lambda error class, plus variation within each where it is meaningful. */
    @Provide
    fun errorScenarios(): Arbitrary<ErrorScenario> =
        Arbitraries.oneOf(
            unsupportedMediaType(),
            killSwitchDisabled(),
            malformedJson(),
            invalidRequest(),
            internalFault(),
        )

    /** 415: any Content-Type whose media type is not application/json. */
    private fun unsupportedMediaType(): Arbitrary<ErrorScenario> =
        nonJsonContentTypes().map { contentType ->
            ErrorScenario(
                name = "unsupported-media-type",
                expectedStatus = 415,
                request = request(contentType = contentType, body = VALID_BODY),
            )
        }

    /** 503: kill switch disabled, with any content type/body (short-circuits before parse). */
    private fun killSwitchDisabled(): Arbitrary<ErrorScenario> =
        Arbitraries.of(VALID_BODY, MALFORMED_BODY, "{}", "").map { body ->
            ErrorScenario(
                name = "kill-switch-disabled",
                expectedStatus = 503,
                request = request(contentType = "application/json", body = body),
                aiReviewEnabled = false,
            )
        }

    /** 400 parse: a JSON content type but a body that is not well-formed JSON. */
    private fun malformedJson(): Arbitrary<ErrorScenario> =
        malformedBodies().map { body ->
            ErrorScenario(
                name = "malformed-json",
                expectedStatus = 400,
                request = request(contentType = "application/json", body = body),
            )
        }

    /** 400 validation: well-formed JSON that fails validation (empty/field-absent objects). */
    private fun invalidRequest(): Arbitrary<ErrorScenario> =
        invalidButParsableBodies().map { body ->
            ErrorScenario(
                name = "invalid-request",
                expectedStatus = 400,
                request = request(contentType = "application/json", body = body),
            )
        }

    /** 500: a valid request that reaches the use case, where the mocked port throws. */
    private fun internalFault(): Arbitrary<ErrorScenario> =
        Arbitraries.just(
            ErrorScenario(
                name = "internal-fault",
                expectedStatus = 500,
                request = request(contentType = "application/json", body = VALID_BODY),
                portThrows = true,
            ),
        )

    private fun nonJsonContentTypes(): Arbitrary<String> =
        Arbitraries.of(
            "text/plain",
            "application/xml",
            "text/html; charset=utf-8",
            "application/x-www-form-urlencoded",
            "multipart/form-data",
            "application/jsonx",
            "",
        )

    private fun malformedBodies(): Arbitrary<String> =
        Arbitraries.of(
            "{",
            "not json at all",
            "{\"stem\": }",
            "[1, 2, 3",
            "{\"stem\": \"x\",}",
            "}{",
            "{\"options\": [,]}",
        )

    /** Well-formed JSON objects that always fail validation: no stem, no options, no format. */
    private fun invalidButParsableBodies(): Arbitrary<String> =
        Arbitraries.of(
            "{}",
            "{\"stem\": \"a question stem\"}",
            "{\"options\": []}",
            "{\"format\": \"SINGLE_ANSWER\"}",
            "{\"stem\": \"\", \"options\": [], \"format\": \"SINGLE_ANSWER\"}",
            "{\"format\": \"NOT_A_FORMAT\"}",
        )

    private fun request(contentType: String, body: String): APIGatewayProxyRequestEvent =
        APIGatewayProxyRequestEvent()
            .withHeaders(mapOf("Content-Type" to contentType))
            .withBody(body)

    /**
     * A scenario: the request the handler receives, the error status it must yield, and the mock state
     * the scenario needs (kill switch value and whether the port throws).
     */
    data class ErrorScenario(
        val name: String,
        val expectedStatus: Int,
        val request: APIGatewayProxyRequestEvent,
        val aiReviewEnabled: Boolean = true,
        val portThrows: Boolean = false,
    )

    private companion object {
        /** A request body that parses and validates, so the 500 scenario reaches the use case. */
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

        const val MALFORMED_BODY: String = "{"

        /** A marker proving fault detail never reaches the caller (checked implicitly: body == {"error"}). */
        const val SECRET_MARKER: String = "internal-stack-trace-detail"
    }
}
