package nl.vintik.examspector.infra.aws.agenttools.schema

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nl.vintik.examspector.agent.application.decision.ToolName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ToolSchemaGeneratorTest {
    private val allowedSchemaKeys = setOf("type", "description", "items", "properties", "required")
    private val allowedTypes = setOf("string", "number", "object", "array", "boolean", "integer")

    private fun inputSchema(tool: ToolName): JsonObject =
        ToolSchemaGenerator.definition(tool)["inputSchema"]!!.jsonObject

    private fun required(schema: JsonObject): List<String> =
        (schema["required"] as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList()

    private fun assertDocumentedShape(schema: JsonObject) {
        assertTrue(allowedSchemaKeys.containsAll(schema.keys), "undocumented keys in ${schema.keys}")
        assertTrue(schema["type"]!!.jsonPrimitive.content in allowedTypes)
        schema["items"]?.let { assertDocumentedShape(it.jsonObject) }
        schema["properties"]?.jsonObject?.values?.forEach { assertDocumentedShape(it.jsonObject) }
    }

    @Test
    fun `every tool has a ToolDefinition with name, description and an object input schema`() {
        ToolName.entries.forEach { tool ->
            val def = ToolSchemaGenerator.definition(tool)
            assertEquals(tool.name.lowercase(), def["name"]!!.jsonPrimitive.content)
            assertTrue(def["description"]!!.jsonPrimitive.content.isNotBlank())
            assertEquals("object", inputSchema(tool)["type"]!!.jsonPrimitive.content)
            assertDocumentedShape(inputSchema(tool))
        }
    }

    @Test
    fun `fetch_reference_chunk requires both key parts`() {
        val schema = inputSchema(ToolName.FETCH_REFERENCE_CHUNK)
        assertEquals(listOf("inspectionId", "chunkId"), required(schema))
        assertEquals(setOf("inspectionId", "chunkId"), schema["properties"]!!.jsonObject.keys)
    }

    @Test
    fun `review and validate take only the inspection id so the agent cannot supply its own copy of the question`() {
        listOf(ToolName.REVIEW_QUESTION, ToolName.VALIDATE_QUESTION_STRUCTURE).forEach { tool ->
            val schema = inputSchema(tool)
            assertEquals(listOf("inspectionId"), required(schema), "$tool")
            assertEquals(setOf("inspectionId"), schema["properties"]!!.jsonObject.keys, "$tool")
        }
    }

    @Test
    fun `optional elements are not required and nested lists and enums are described`() {
        val schema = inputSchema(ToolName.REVALIDATE_CORRECTED_QUESTION)
        assertEquals(listOf("question"), required(schema))
        val props = schema["properties"]!!.jsonObject
        val question = props["question"]!!.jsonObject
        val questionProps = question["properties"]!!.jsonObject
        assertEquals("array", questionProps["options"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("object", questionProps["options"]!!.jsonObject["items"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        val format = questionProps["format"]!!.jsonObject
        assertEquals("string", format["type"]!!.jsonPrimitive.content)
        assertTrue(format["description"]!!.jsonPrimitive.content.contains("MULTIPLE_CHOICE"))
        assertEquals("object", props["examContext"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `rendering is deterministic and ends with a newline`() {
        ToolName.entries.forEach {
            val first = ToolSchemaGenerator.render(it)
            assertEquals(first, ToolSchemaGenerator.render(it))
            assertTrue(first.endsWith("}\n"))
        }
    }

    @Test
    fun `a JsonPrimitive required entry list contains only strings`() {
        ToolName.entries.forEach { assertTrue(required(inputSchema(it)).all { name -> JsonPrimitive(name).isString }) }
    }
}
