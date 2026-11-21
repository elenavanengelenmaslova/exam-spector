package nl.vintik.examspector.infra.aws.agentorchestrator

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyResponseEvent
import io.mockk.mockk
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.Tag
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.VerdictOutcome
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.InspectionSnapshot
import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.application.port.ReferenceChunkPort
import nl.vintik.examspector.agent.application.port.RepairStorePort
import nl.vintik.examspector.agent.application.port.StoredInspection
import nl.vintik.examspector.agent.domain.model.ChunkId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Feature: investigative-review-and-repair, Property 22: Error bodies are uniform.
 *
 * For any failure raised by the Inspection API handler (bad media type, malformed or invalid body, a store
 * or runner fault carrying a secret-bearing message, an unknown route or id), the body is a JSON object with
 * exactly one field `error` holding a string, and it contains no stack trace, exception class name, model
 * error text, policy detail or caller content.
 *
 * Scope note: the tool Lambda handlers do not use the `{"error"}` envelope. They return the fixed
 * `{"status":"FAILED","reason":<enum>}` shape, whose only variable part is a [FailureReason] name, so no
 * free text can leak by construction (covered by the tool handler tests). This property covers the API.
 *
 * **Validates: Requirements 10.5**
 */
@Tag("Property 22")
class UniformErrorBodyProperty {

    /** A fault scenario; [secret] is embedded in the input and in every thrown exception message. */
    data class Scenario(val kind: Kind, val secret: String)

    enum class Kind {
        WRONG_MEDIA_TYPE,
        MALFORMED_BODY,
        NULL_BODY,
        INVALID_CHUNK_ID,
        BLANK_STEM,
        CREATE_FAULT,
        INVOKE_FAULT,
        SNAPSHOT_FAULT,
        MALFORMED_ID,
        UNKNOWN_METHOD,
    }

    /** Message and class name both carry hostile detail that must never reach a response. */
    private class BedrockThrottlingPolicyDeniedException(message: String) : RuntimeException(message)

    private val validId = "i-" + "a".repeat(32)

    @Provide
    fun scenarios(): Arbitrary<Scenario> =
        Arbitraries.of(*Kind.values()).flatMap { kind ->
            Arbitraries.strings().alpha().numeric().ofMinLength(8).ofMaxLength(24)
                .map { Scenario(kind, "SECRET$it") }
        }

    @Property(tries = 200)
    fun `every handler failure has a single error field and no leaked detail`(
        @ForAll("scenarios") scenario: Scenario,
    ) {
        val response = run(scenario)
        val body = requireNotNull(response.body) { "error response must have a body" }

        assertTrue(response.statusCode in 400..599, "expected an error status but was ${response.statusCode}")
        val parsed = Json.parseToJsonElement(body)
        assertTrue(parsed is JsonObject, "body must be a JSON object")
        val obj = parsed.jsonObject
        assertEquals(setOf("error"), obj.keys, "body must have exactly one field `error`")
        val message = obj.getValue("error")
        assertTrue(message is JsonPrimitive && message.isString && message.content.isNotBlank())

        val lower = body.lowercase()
        assertFalse(body.contains(scenario.secret), "caller or exception content leaked")
        FORBIDDEN.forEach { assertFalse(lower.contains(it.lowercase()), "leaked '$it' in: $body") }
    }

    private fun run(scenario: Scenario): APIGatewayProxyResponseEvent {
        val secret = scenario.secret
        val fault = { BedrockThrottlingPolicyDeniedException("Cedar policy denied ${secret} at com.amazonaws.Foo") }
        val handler = InspectionApiHandler(
            chunks = object : ReferenceChunkPort {
                override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) {
                    if (scenario.kind == Kind.CREATE_FAULT) throw fault()
                }

                override suspend fun chunk(inspectionId: InspectionId, chunkId: ChunkId): ReferenceChunk? = null
            },
            store = object : RepairStorePort {
                override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) = error("unused")
                override suspend fun snapshot(inspectionId: InspectionId): InspectionSnapshot? =
                    if (scenario.kind == Kind.SNAPSHOT_FAULT) throw fault() else null

                override suspend fun markRunning(inspectionId: InspectionId) = Unit
                override suspend fun load(inspectionId: InspectionId): StoredInspection? = null
                override suspend fun complete(inspectionId: InspectionId, outcome: VerdictOutcome) = Unit
                override suspend fun fail(inspectionId: InspectionId, reason: FailureReason) = Unit
            },
            runner = object : LambdaInvokerPort {
                override suspend fun invokeRunner(inspectionId: InspectionId) {
                    if (scenario.kind == Kind.INVOKE_FAULT) throw fault()
                }
            },
        )
        return handler.handleRequest(request(scenario), mockk<Context>(relaxed = true))
    }

    private fun request(scenario: Scenario): APIGatewayProxyRequestEvent {
        val secret = scenario.secret
        val json = mapOf("content-type" to "application/json")
        fun body(stem: String = secret, chunkId: String = "c-1") =
            """{"stem":"$stem","format":"SINGLE_ANSWER",
               "options":[{"id":"a","text":"A","isCorrect":true},{"id":"b","text":"B","isCorrect":false}],
               "referenceChunks":[{"chunkId":"$chunkId","text":"$secret"}]}"""
        fun post(headers: Map<String, String>?, body: String?) =
            APIGatewayProxyRequestEvent().withHttpMethod("POST").withHeaders(headers).withBody(body)
        fun get(id: String) =
            APIGatewayProxyRequestEvent().withHttpMethod("GET").withPathParameters(mapOf("inspectionId" to id))

        return when (scenario.kind) {
            Kind.WRONG_MEDIA_TYPE -> post(mapOf("content-type" to "text/plain; $secret"), body())
            Kind.MALFORMED_BODY -> post(json, "{\"stem\": \"$secret\", ")
            Kind.NULL_BODY -> post(json, null)
            Kind.INVALID_CHUNK_ID -> post(json, body(chunkId = "bad id $secret!"))
            Kind.BLANK_STEM -> post(json, body(stem = "   "))
            Kind.CREATE_FAULT, Kind.INVOKE_FAULT -> post(json, body())
            Kind.SNAPSHOT_FAULT -> get(validId)
            Kind.MALFORMED_ID -> get("../$secret")
            Kind.UNKNOWN_METHOD -> APIGatewayProxyRequestEvent().withHttpMethod("DELETE").withPath("/$secret")
        }
    }

    private companion object {
        val FORBIDDEN = listOf(
            "Exception", "stacktrace", "\tat ", "\n\tat", "java.", "kotlin.", "kotlinx.", "com.amazonaws",
            "aws.sdk", "nl.vintik", "Bedrock", "Throttling", "Cedar", "policy", "Guardrail", "AccessDenied",
        )
    }
}
