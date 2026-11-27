package nl.vintik.examspector.infra.aws.agentorchestrator

import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.serializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Configuration-contract tests for the public inspection DTOs (Req 10.1, 10.5, 10.6). Zero model cost. */
class InspectionDtosTest {

    private fun names(descriptor: SerialDescriptor): Set<String> =
        (0 until descriptor.elementsCount).map { descriptor.getElementName(it) }.toSet()

    @Test
    fun `request declares exactly the flat fields and no harness override field`() {
        val declared = names(serializer<InspectionRequest>().descriptor)
        assertEquals(setOf("stem", "options", "format", "examContext", "referenceChunks"), declared)

        val forbidden = listOf(
            "model", "prompt", "tool", "limit", "maxiterations", "maxtokens",
            "timeoutseconds", "temperature", "actor", "session", "skills", "memory",
        )
        val everyName = declared + names(serializer<ReferenceChunkDto>().descriptor)
        everyName.map { it.lowercase() }.forEach { name ->
            forbidden.forEach { assertFalse(name.contains(it), "request field '$name' looks like an override") }
        }
    }

    @Test
    fun `reference chunk declares chunkId text and a string source`() {
        val descriptor = serializer<ReferenceChunkDto>().descriptor
        assertEquals(setOf("chunkId", "text", "source"), names(descriptor))
        val source = descriptor.getElementDescriptor(descriptor.getElementIndex("source"))
        assertEquals("kotlin.String", source.serialName.removeSuffix("?"))
    }

    @Test
    fun `responses carry status and report and the fixed failure reason only`() {
        assertEquals(
            setOf("inspectionId", "status", "report", "failureReason", "sessionId", "stopReason"),
            names(serializer<InspectionStatusResponse>().descriptor),
        )
        assertEquals(setOf("inspectionId", "status"), names(serializer<InspectionAcceptedResponse>().descriptor))
    }

    @Test
    fun `error envelope has exactly one field named error`() {
        assertEquals(setOf("error"), names(serializer<InspectionErrorResponse>().descriptor))
        val body = inspectionJson.encodeToString(InspectionErrorResponse("x"))
        assertEquals(setOf("error"), Json.parseToJsonElement(body).jsonObject.keys)
    }

    @Test
    fun `absent optional response fields are omitted from the wire`() {
        val body = inspectionJson.encodeToString(InspectionStatusResponse("id", "RUNNING"))
        assertEquals(setOf("inspectionId", "status"), Json.parseToJsonElement(body).jsonObject.keys)
    }

    @Test
    fun `generic error body carries no class name or internal detail`() {
        val body = InspectionResponses.error(500, "The inspection request could not be completed.").body
        listOf("Exception", "at nl.", "stack", "Bedrock", "Cedar", "policy", "Throwable").forEach {
            assertFalse(body.contains(it, ignoreCase = true), it)
        }
        assertTrue(body.startsWith("{\"error\":"))
    }
}
