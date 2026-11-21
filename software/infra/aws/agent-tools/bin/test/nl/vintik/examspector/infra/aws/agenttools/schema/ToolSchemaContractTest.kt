package nl.vintik.examspector.infra.aws.agenttools.schema

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.infra.aws.agenttools.tool.FetchReferenceChunkInput
import nl.vintik.examspector.infra.aws.agenttools.tool.RevalidateCorrectedQuestionInput
import nl.vintik.examspector.infra.aws.agenttools.tool.ReviewQuestionInput
import nl.vintik.examspector.infra.aws.agenttools.tool.ValidateQuestionStructureInput
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Configuration-contract test (Req 7.8, 12): the committed Gateway tool schemas are the Kotlin input types'
 * contract. Zero model cost, no AWS.
 */
class ToolSchemaContractTest {
    private val expectedTools = setOf(
        "validate_question_structure",
        "review_question",
        "fetch_reference_chunk",
        "revalidate_corrected_question",
    )

    /** Independent of [ToolSchemaGenerator]'s own table: the descriptor each tool's schema must mirror. */
    private val inputSerializers: Map<String, KSerializer<*>> = mapOf(
        "validate_question_structure" to ValidateQuestionStructureInput.serializer(),
        "review_question" to ReviewQuestionInput.serializer(),
        "fetch_reference_chunk" to FetchReferenceChunkInput.serializer(),
        "revalidate_corrected_question" to RevalidateCorrectedQuestionInput.serializer(),
    )

    private val schemaDir: Path by lazy { repoRoot().resolve("deployment/aws/sam/tool-schemas") }

    private fun repoRoot(): Path {
        var dir: Path? = Path.of("").toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) dir = dir.parent
        return checkNotNull(dir) { "settings.gradle.kts not found above ${Path.of("").toAbsolutePath()}" }
    }

    private fun committed(tool: String): JsonObject =
        Json.parseToJsonElement(schemaDir.resolve("$tool.json").readText()).jsonObject

    @Test
    fun `exactly the four expected schemas are committed and no extras`() {
        val files = Files.list(schemaDir).use { stream -> stream.toList() }
        assertTrue(files.all { it.extension == "json" }, "unexpected non-json files: $files")
        assertEquals(expectedTools, files.map { it.nameWithoutExtension }.toSet())
        assertEquals(4, files.size)
        assertEquals(expectedTools, ToolName.entries.map { ToolSchemaGenerator.wireName(it) }.toSet())
        assertEquals(expectedTools, inputSerializers.keys)
    }

    @Test
    fun `committed schemas equal freshly generated ones`() {
        ToolName.entries.forEach { tool ->
            val name = ToolSchemaGenerator.wireName(tool)
            assertEquals(
                ToolSchemaGenerator.render(tool),
                schemaDir.resolve("$name.json").readText(),
                "$name.json is stale; run ./gradlew :software:infra:aws:agent-tools:generateToolSchemas",
            )
        }
    }

    @Test
    fun `committed schemas match the Kotlin input descriptors in names, types and required fields`() {
        expectedTools.forEach { tool ->
            val def = committed(tool)
            assertEquals(tool, def["name"]!!.jsonPrimitive.content)
            assertTrue(def["description"]!!.jsonPrimitive.content.isNotBlank(), "$tool has no description")
            assertMatches(tool, def["inputSchema"]!!.jsonObject, inputSerializers.getValue(tool).descriptor)
        }
    }

    @Test
    fun `revalidate schema declares the untrusted agent fields as optional and no revalidation`() {
        val schema = committed("revalidate_corrected_question")["inputSchema"]!!.jsonObject
        val props = schema["properties"]!!.jsonObject
        listOf("changes", "citations", "agentFindings").forEach { name ->
            assertTrue(name in props.keys, "$name missing from the revalidate schema")
            assertEquals("array", props.getValue(name).jsonObject["type"]!!.jsonPrimitive.content)
        }
        assertTrue("revalidation" !in props.keys, "an agent-supplied revalidation must not be declared")
        assertEquals(setOf("question"), requiredOf(schema))
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun assertMatches(path: String, schema: JsonObject, descriptor: SerialDescriptor) {
        if (descriptor.isInline) return assertMatches(path, schema, descriptor.getElementDescriptor(0))
        val kind = descriptor.kind
        assertEquals(expectedType(kind, path), schema["type"]!!.jsonPrimitive.content, "type at $path")
        when (kind) {
            StructureKind.CLASS, StructureKind.OBJECT -> {
                val props = schema["properties"]?.jsonObject ?: JsonObject(emptyMap())
                assertEquals(descriptor.elementNames.toList(), props.keys.toList(), "field names at $path")
                val required = descriptor.elementNames.filterIndexed { i, _ -> !descriptor.isElementOptional(i) }
                assertEquals(required.toSet(), requiredOf(schema), "required fields at $path")
                descriptor.elementNames.forEachIndexed { i, n ->
                    assertMatches("$path.$n", props.getValue(n).jsonObject, descriptor.getElementDescriptor(i))
                }
            }
            StructureKind.LIST -> assertMatches(
                "$path[]", schema["items"]!!.jsonObject, descriptor.getElementDescriptor(0),
            )
            PolymorphicKind.SEALED -> {
                val subs = descriptor.getElementDescriptor(1)
                val props = schema["properties"]!!.jsonObject
                assertEquals(setOf("type"), requiredOf(schema), "required fields at $path")
                val expectedNames = linkedSetOf("type")
                for (i in 0 until subs.elementsCount) {
                    val sub = subs.getElementDescriptor(i)
                    for (j in 0 until sub.elementsCount) {
                        val n = sub.getElementName(j)
                        // First subclass declaring a name wins, as in the generator's union.
                        if (expectedNames.add(n)) {
                            assertMatches("$path.$n", props.getValue(n).jsonObject, sub.getElementDescriptor(j))
                        }
                    }
                }
                assertEquals(expectedNames.toList(), props.keys.toList(), "field names at $path")
            }
            else -> Unit // primitives, enums, maps: the type check above is the whole contract
        }
    }

    private fun requiredOf(schema: JsonObject): Set<String> =
        (schema["required"] as? JsonArray)?.jsonArray?.map { it.jsonPrimitive.content }?.toSet() ?: emptySet()

    @OptIn(ExperimentalSerializationApi::class)
    private fun expectedType(kind: SerialKind, path: String): String = when (kind) {
        PrimitiveKind.STRING, PrimitiveKind.CHAR, SerialKind.ENUM -> "string"
        PrimitiveKind.BOOLEAN -> "boolean"
        PrimitiveKind.BYTE, PrimitiveKind.SHORT, PrimitiveKind.INT, PrimitiveKind.LONG -> "integer"
        PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE -> "number"
        StructureKind.LIST -> "array"
        StructureKind.MAP, StructureKind.CLASS, StructureKind.OBJECT, PolymorphicKind.SEALED -> "object"
        else -> error("Unsupported kind $kind at $path")
    }
}
