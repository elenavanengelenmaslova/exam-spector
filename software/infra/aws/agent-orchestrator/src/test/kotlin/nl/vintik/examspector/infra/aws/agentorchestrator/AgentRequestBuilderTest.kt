package nl.vintik.examspector.infra.aws.agentorchestrator

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nl.vintik.examspector.agent.application.port.AgentRequest
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.domain.model.ChunkId
import org.junit.jupiter.api.assertThrows
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AgentRequestBuilderTest {

    private fun instanceFields(type: Class<*>): Set<String> =
        type.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }.map { it.name }.toSet()

    private val config = HarnessConfig("arn:harness", "DEFAULT", 10, 4000, 120)
    private val builder = AgentRequestBuilder(config)

    /** Every Harness_Override named in Req 10.1. */
    private val overrideNames = listOf(
        "model", "systemPrompt", "tools", "allowedTools", "skills",
        "maxIterations", "maxTokens", "timeoutSeconds", "actorId",
    )

    private val baseBody = """
        {"stem":"A valid stem","format":"SINGLE_ANSWER",
         "options":[{"id":"a","text":"A","isCorrect":true},{"id":"b","text":"B","isCorrect":false}],
         "referenceChunks":[{"chunkId":"c-1","text":"CHUNK-TEXT-XYZ"}]%s}
    """.trimIndent()

    private fun requestFrom(extra: String): AgentRequest {
        val dto = inspectionJson.decodeFromString<InspectionRequest>(baseBody.format(extra))
        val valid = InspectionRequestValidator.validate(dto) as InspectionValidation.Valid
        val inspection = Inspection(
            id = InspectionId("current-id"),
            question = valid.question.copy(examContext = null),
            examContext = valid.question.examContext,
        )
        return builder.build(inspection, valid.chunks.map { it.chunkId })
    }

    @Test
    fun `each override name in the request yields an AgentRequest equal to one without it`() {
        val baseline = requestFrom("")
        overrideNames.forEach { name ->
            assertEquals(baseline, requestFrom(",\"$name\":\"attacker-value\""), "override $name leaked")
            assertEquals(baseline, requestFrom(",\"$name\":{\"x\":[1,2]}"), "object override $name leaked")
        }
    }

    @Test
    fun `all overrides together are dropped`() {
        val extra = overrideNames.joinToString(separator = "") { ",\"$it\":\"x\"" }
        assertEquals(requestFrom(""), requestFrom(extra))
    }

    @Test
    fun `request DTO declares no override field`() {
        val declared = instanceFields(InspectionRequest::class.java)
        assertTrue(declared.intersect(overrideNames.toSet()).isEmpty())
    }

    @Test
    fun `user message is structured json with inspection id and chunk ids and no chunk text`() {
        val message = builder.userMessage(requestFrom(""))
        val obj = Json.parseToJsonElement(message).jsonObject
        assertEquals(setOf("inspectionId", "question", "chunkIds"), obj.keys)
        assertEquals("current-id", obj["inspectionId"]?.jsonPrimitive?.content)
        assertEquals(listOf("c-1"), (obj["chunkIds"] as JsonArray).map { it.jsonPrimitive.content })
        assertFalse(message.contains("CHUNK-TEXT-XYZ"))
    }

    @Test
    fun `user message carries the id of the inspection it was built for`() {
        val request = builder.build(
            Inspection(InspectionId("other-id"), requestFrom("").question),
            listOf(ChunkId("c-9")),
        )
        val obj = Json.parseToJsonElement(builder.userMessage(request)).jsonObject
        assertEquals("other-id", obj["inspectionId"]?.jsonPrimitive?.content)
    }

    @Test
    fun `agent request holds only the current scope chunk ids`() {
        val request = builder.build(
            Inspection(InspectionId("current-id"), requestFrom("").question),
            listOf(ChunkId("c-1")),
        )
        assertEquals(listOf(ChunkId("c-1")), request.chunkIds)
    }

    @Test
    fun `harness config has exactly the five server-owned fields plus the eval-only model override`() {
        val names = instanceFields(HarnessConfig::class.java)
        assertEquals(
            setOf("harnessArn", "endpointName", "maxIterations", "maxTokens", "timeoutSeconds", "modelOverride"),
            names,
        )
    }

    @Test
    fun `model override is off by default and only an explicit approved setting enables it`() {
        val env = mapOf(
            "HARNESS_ARN" to "arn:h", "HARNESS_ENDPOINT_NAME" to "DEFAULT",
            "HARNESS_MAX_ITERATIONS" to "8", "HARNESS_MAX_TOKENS" to "2000", "HARNESS_TIMEOUT_SECONDS" to "60",
        )
        assertEquals(null, HarnessConfig.fromEnvironment(env).modelOverride)
        // an id without the flag, the flag without an id, and an unapproved family all fail fast
        assertThrows<IllegalArgumentException> { HarnessConfig.fromEnvironment(env + ("EVAL_MODEL_OVERRIDE_ID" to "openai.gpt-oss-120b-1:0")) }
        assertThrows<IllegalArgumentException> { HarnessConfig.fromEnvironment(env + ("EVAL_MODEL_OVERRIDE_ENABLED" to "true")) }
        assertThrows<IllegalArgumentException> {
            HarnessConfig.fromEnvironment(
                env + mapOf("EVAL_MODEL_OVERRIDE_ENABLED" to "true", "EVAL_MODEL_OVERRIDE_ID" to "anthropic.claude-3-haiku-20240307-v1:0"),
            )
        }
        val on = HarnessConfig.fromEnvironment(
            env + mapOf("EVAL_MODEL_OVERRIDE_ENABLED" to "true", "EVAL_MODEL_OVERRIDE_ID" to "openai.gpt-oss-120b-1:0"),
        )
        assertEquals("openai.gpt-oss-120b-1:0", on.modelOverride?.modelId)
    }

    @Test
    fun `harness config is read from the environment`() {
        val env = mapOf(
            "HARNESS_ARN" to "arn:h", "HARNESS_ENDPOINT_NAME" to "DEFAULT",
            "HARNESS_MAX_ITERATIONS" to "8", "HARNESS_MAX_TOKENS" to "2000", "HARNESS_TIMEOUT_SECONDS" to "60",
        )
        assertEquals(HarnessConfig("arn:h", "DEFAULT", 8, 2000, 60), HarnessConfig.fromEnvironment(env))
        assertThrows<IllegalArgumentException> { HarnessConfig.fromEnvironment(env - "HARNESS_MAX_TOKENS") }
        assertThrows<IllegalArgumentException> { HarnessConfig.fromEnvironment(env + ("HARNESS_ARN" to " ")) }
    }
}
