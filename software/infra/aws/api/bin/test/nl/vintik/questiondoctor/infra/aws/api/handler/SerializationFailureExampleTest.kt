package nl.vintik.questiondoctor.infra.aws.api.handler

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import nl.vintik.questiondoctor.application.port.AiReviewPort
import nl.vintik.questiondoctor.application.usecase.ReviewQuestionUseCase
import nl.vintik.questiondoctor.domain.model.Assessment
import nl.vintik.questiondoctor.domain.model.EvidenceBasis
import nl.vintik.questiondoctor.domain.model.QuestionUnderReview
import nl.vintik.questiondoctor.domain.model.ReviewDimension
import nl.vintik.questiondoctor.domain.model.Verdict
import nl.vintik.questiondoctor.infra.aws.api.dto.AnswerOptionDto
import nl.vintik.questiondoctor.infra.aws.api.dto.QuestionFormatDto
import nl.vintik.questiondoctor.infra.aws.api.dto.ReviewRequest
import nl.vintik.questiondoctor.infra.aws.api.serialization.encodeReviewReport
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

/**
 * Example test for the handler's serialization-failure path (design "Unit / example tests"; R7.7).
 *
 * This is an example (not property) test: it exercises one concrete, otherwise-unreachable fault — the
 * response encoder throwing after a review has completed — which the property tests do not cover
 * because `ReviewReport` always encodes successfully under normal operation. It drives the real
 * [ReviewHandler] pipeline all the way to step 7 (serialize) and then forces `encodeReviewReport` to
 * throw by stubbing the top-level encoder.
 *
 * The injection seam is `mockkStatic` on the `ReviewReportEncoding.kt` file facade: the handler calls
 * the top-level `encodeReviewReport(report)` for the success body, so stubbing it to throw is exactly
 * the design's "inject a serializer/encoder that throws" without changing production code.
 *
 * Asserted (R7.7, R9.3):
 * - the response status is `500`;
 * - the body is the uniform `{"error": <non-empty string>}` envelope — exactly one top-level key;
 * - the body is **not a partial report**: it carries no `assessments` key and none of the request's
 *   payload content (stem / option text) leaks into the error.
 *
 * The [AiReviewPort] is a MockK mock bound through Koin so the use case returns a real [ReviewReport]
 * for the encoder to then fail on; Bedrock is never called (see testing-and-evals steering).
 */
class SerializationFailureExampleTest {

    @AfterEach
    fun tearDown() {
        unmockkStatic(ENCODER_FACADE)
        if (GlobalContext.getOrNull() != null) {
            stopKoin()
        }
    }

    @Test
    fun `a serialization failure returns a 500 generic envelope with no partial report`() {
        startKoinWithReviewingPort()

        // Force the response encoder to throw AFTER the review has completed (step 7 of the pipeline).
        mockkStatic(ENCODER_FACADE)
        every { encodeReviewReport(any()) } throws
            RuntimeException("kotlinx.serialization boom at ReviewReportEncoding.kt:99 secret=sk-live-xyz")

        val handler = ReviewHandler()
        val response = handler.handleRequest(validRequestEvent(), mockk<Context>(relaxed = true))

        assertEquals(500, response.statusCode, "a serialization failure must map to 500")

        assertEquals(
            "application/json",
            response.headers?.get("Content-Type"),
            "the error response must still set the JSON content type",
        )

        val body = response.body
        assertNotNull(body, "a 500 must still carry an error body")

        val parsed = Json.parseToJsonElement(body!!)
        val obj = assertInstanceOf(JsonObject::class.java, parsed, "body must be a JSON object")

        // Uniform envelope: exactly one top-level key 'error' with a non-empty string (R9.1 via R7.7).
        assertEquals(setOf("error"), obj.keys, "body must have exactly the {\"error\": …} shape")
        val errorPrimitive = assertInstanceOf(
            JsonPrimitive::class.java,
            obj["error"],
            "error must be a JSON string",
        )
        assertTrue(errorPrimitive.isString, "error must be a JSON string")
        assertFalse(obj.getValue("error").jsonPrimitive.content.isBlank(), "the error message must be non-empty")

        // No partial report: the (would-be) success shape must not leak through.
        assertFalse(
            obj.containsKey("assessments"),
            "a serialization failure must NOT return a partial report; got $obj",
        )

        // No payload content in the error (R7.7 — no echoed input, no internal detail).
        val message = obj.getValue("error").jsonPrimitive.content
        assertFalse(message.contains(STEM), "the stem must not leak into the error; was: $message")
        assertFalse(message.contains(OPTION_TEXT_A), "option text must not leak into the error; was: $message")
        assertFalse(
            message.contains(".kt:") || message.contains("secret") || message.contains("Exception"),
            "the error message must not contain internal detail; was: $message",
        )
    }

    /**
     * Starts Koin with a MockK [AiReviewPort] that returns a benign assessment for any dimension, plus
     * the use case resolved against it. Starting Koin here means [ReviewHandler]'s constructor finds the
     * context already up, so `KoinBootstrap.init()` is a no-op and the Bedrock adapter is never wired.
     */
    private fun startKoinWithReviewingPort() {
        if (GlobalContext.getOrNull() != null) {
            stopKoin()
        }
        val port = mockk<AiReviewPort>()
        coEvery { port.assess(any<ReviewDimension>(), any<QuestionUnderReview>()) } answers {
            Assessment(
                dimension = firstArg(),
                verdict = Verdict.PASS,
                explanation = "ok",
                evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE,
            )
        }
        startKoin {
            modules(
                module {
                    single<AiReviewPort> { port }
                    single { ReviewQuestionUseCase(aiReview = get()) }
                },
            )
        }
    }

    /** A well-formed, schema-valid, JSON-typed request so the pipeline reaches the serialize step. */
    private fun validRequestEvent(): APIGatewayProxyRequestEvent {
        val request = ReviewRequest(
            stem = STEM,
            options = listOf(
                AnswerOptionDto(id = "a", text = OPTION_TEXT_A, isCorrect = true),
                AnswerOptionDto(id = "b", text = OPTION_TEXT_B, isCorrect = false),
            ),
            format = QuestionFormatDto.SINGLE_ANSWER.name,
            examContext = null,
        )
        return APIGatewayProxyRequestEvent()
            .withHeaders(mapOf("Content-Type" to "application/json"))
            .withBody(Json.encodeToString(ReviewRequest.serializer(), request))
    }

    private companion object {
        /** JVM file facade for the top-level `encodeReviewReport` so `mockkStatic` can stub it. */
        const val ENCODER_FACADE = "nl.vintik.questiondoctor.infra.aws.api.serialization.ReviewReportEncodingKt"

        const val STEM = "Which service runs code without provisioning servers?"
        const val OPTION_TEXT_A = "AWS Lambda"
        const val OPTION_TEXT_B = "Amazon EC2"
    }
}
