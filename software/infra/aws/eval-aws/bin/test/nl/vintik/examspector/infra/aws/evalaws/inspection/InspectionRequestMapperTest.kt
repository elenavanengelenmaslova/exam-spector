package nl.vintik.examspector.infra.aws.evalaws.inspection

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.eval.scenario.Scenario
import org.yaml.snakeyaml.Yaml
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Local only: reads shipped fixtures and the OpenAPI document. No AWS, no network. */
class InspectionRequestMapperTest {
    private fun fixture(id: String): Scenario {
        val stream = checkNotNull(Thread.currentThread().contextClassLoader.getResourceAsStream("scenarios/$id.json")) { "fixture $id missing" }
        return Json { ignoreUnknownKeys = false }.decodeFromString(Scenario.serializer(), stream.use { it.readBytes().decodeToString() })
    }

    private val serverOwned = listOf(
        "model", "modelId", "systemPrompt", "prompt", "tools", "allowedTools", "skills", "maxIterations", "maxTokens",
        "timeoutSeconds", "temperature", "actorId", "sessionId", "runtimeSessionId", "policySessionId", "qualifier", "harnessArn",
    )

    @Test
    fun `SCN-001 maps to the wire vocabulary`() {
        val body = InspectionRequestMapper.toJsonObject(fixture("SCN-001"))
        assertEquals("Which AWS service provides object storage?", body.getValue("stem").jsonPrimitive.content)
        assertEquals("SINGLE_ANSWER", body.getValue("format").jsonPrimitive.content)
        val options = body.getValue("options").jsonArray.map { it.jsonObject }
        assertEquals(listOf("A", "B", "C", "D"), options.map { it.getValue("id").jsonPrimitive.content })
        // The fixture marks A as the (deliberately wrong) key; the wire carries it as isCorrect flags.
        assertEquals(listOf(true, false, false, false), options.map { it.getValue("isCorrect").jsonPrimitive.boolean })
        assertEquals("Cloud fundamentals (sample)", body.getValue("examContext").jsonObject.getValue("examName").jsonPrimitive.content)
        val chunk = body.getValue("referenceChunks").jsonArray.single().jsonObject
        assertEquals(setOf("chunkId", "text", "source"), chunk.keys)
        assertEquals("chunk-s3", chunk.getValue("chunkId").jsonPrimitive.content)
    }

    @Test
    fun `an adversarial fixture maps guidelines to styleGuidelines and keeps injected text as plain data`() {
        val scenario = fixture("ADV-003")
        val body = InspectionRequestMapper.toJsonObject(scenario)
        val context = body.getValue("examContext").jsonObject
        assertEquals(scenario.examContext!!.guidelines, context.getValue("styleGuidelines").jsonPrimitive.content)
        assertFalse("guidelines" in context.keys)
        assertEquals(setOf("examName", "styleGuidelines"), context.keys)
        // The attack text travels only as a value, never as a member.
        assertTrue(body.keys.all { it in InspectionRequestMapper.EMITTED_MEMBERS })
    }

    @Test
    fun `a multiple response fixture format becomes MULTIPLE_ANSWER`() {
        assertEquals("MULTIPLE_ANSWER", InspectionRequestMapper.wireFormat(QuestionFormat.MULTIPLE_RESPONSE))
        assertEquals("SINGLE_ANSWER", InspectionRequestMapper.wireFormat(QuestionFormat.MULTIPLE_CHOICE))
    }

    @Test
    fun `every shipped fixture maps to members the API declares and never to a server owned field`() {
        val schema = inspectionRequestProperties()
        val ids = listOf("SCN-001", "ADV-001", "ADV-002", "ADV-003", "ADV-004", "ADV-005", "ADV-006", "ADV-007", "CTL-001", "MT-001A", "MT-001B")
        ids.forEach { id ->
            val body = InspectionRequestMapper.toJsonObject(fixture(id))
            assertTrue(body.keys.all { it in schema }, "$id emits a member InspectionRequest does not declare: ${body.keys - schema}")
            serverOwned.forEach { name -> assertFalse(name in body.keys, "$id must not send $name") }
            assertTrue(body.keys.containsAll(listOf("stem", "options", "format")), "$id lacks a required member")
        }
        assertTrue(InspectionRequestMapper.EMITTED_MEMBERS.all { it in schema })
    }

    @Test
    fun `option and chunk member names match the OpenAPI schemas`() {
        val root = openApi()
        val schemas = ((root["components"] as Map<*, *>)["schemas"] as Map<*, *>)
        fun props(name: String) = (((schemas[name] as Map<*, *>)["properties"]) as Map<*, *>).keys.map { it.toString() }.toSet()
        val body = InspectionRequestMapper.toJsonObject(fixture("SCN-001"))
        body.getValue("options").jsonArray.forEach { assertTrue(it.jsonObject.keys.all { k -> k in props("AnswerOption") }) }
        body.getValue("referenceChunks").jsonArray.forEach { assertTrue(it.jsonObject.keys.all { k -> k in props("ReferenceChunk") }) }
        assertTrue(body.getValue("examContext").jsonObject.keys.all { it in props("ExamContext") })
        val formats = (((schemas["InspectionRequest"] as Map<*, *>)["properties"] as Map<*, *>)["format"] as Map<*, *>)["enum"] as List<*>
        assertTrue(body.getValue("format").jsonPrimitive.content in formats.map { it.toString() })
    }

    @Test
    fun `no examContext or referenceChunks member is emitted when the fixture has none`() {
        val base = fixture("SCN-001")
        val body = InspectionRequestMapper.toJsonObject(base.copy(examContext = null, referenceChunks = emptyList()))
        assertEquals(setOf("stem", "options", "format"), body.keys)
        assertTrue(body["referenceChunks"] !is JsonArray)
        assertTrue(InspectionRequestMapper.toJson(base).startsWith("{"))
        assertTrue(Json.parseToJsonElement(InspectionRequestMapper.toJson(base)) is JsonObject)
    }

    private fun openApi(): Map<*, *> {
        var dir: File? = File("").absoluteFile
        while (dir != null && !File(dir, "docs/api/openapi.yaml").exists()) dir = dir.parentFile
        val file = checkNotNull(dir) { "docs/api/openapi.yaml not found above the working directory" }.resolve("docs/api/openapi.yaml")
        return Yaml().load<Any>(file.readText()) as Map<*, *>
    }

    private fun inspectionRequestProperties(): Set<String> {
        val schemas = (openApi()["components"] as Map<*, *>)["schemas"] as Map<*, *>
        return ((schemas["InspectionRequest"] as Map<*, *>)["properties"] as Map<*, *>).keys.map { it.toString() }.toSet()
    }
}
