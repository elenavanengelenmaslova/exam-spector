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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.infra.aws.agenttools.tool.FetchReferenceChunkInput
import nl.vintik.examspector.infra.aws.agenttools.tool.RevalidateCorrectedQuestionInput
import nl.vintik.examspector.infra.aws.agenttools.tool.ReviewQuestionInput
import nl.vintik.examspector.infra.aws.agenttools.tool.ValidateQuestionStructureInput
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * Generates each Gateway tool's definition from its Kotlin input type's serial descriptor (Req 7.7, 7.8).
 *
 * ## Target format (verified against the AWS docs, not guessed)
 * AgentCore Control API `ToolDefinition`
 * (https://docs.aws.amazon.com/bedrock-agentcore-control/latest/APIReference/API_ToolDefinition.html):
 * `name` (required), `description` (required), `inputSchema` (required, a `SchemaDefinition`) and an
 * optional `outputSchema`. `SchemaDefinition`
 * (https://docs.aws.amazon.com/bedrock-agentcore-control/latest/APIReference/API_SchemaDefinition.html)
 * has exactly: `type` (`string|number|object|array|boolean|integer`, required), `description`, `items`,
 * `properties` (map of `SchemaDefinition`) and `required` (array of strings).
 *
 * Consequences for this generator:
 * - `SchemaDefinition` has **no `enum`, no `nullable` and no `additionalProperties`**. An enum is emitted as
 *   a `string` whose description lists the allowed values; nullability is expressed only by omission from
 *   `required`. Nothing outside the documented field set is emitted.
 * - Each generated file is one `ToolDefinition` object. The `GatewayTarget` inline payload is a list of them,
 *   so the template (task 8) wraps the file in a one-element list.
 *
 * ## Mapping
 * `required` = elements without a default value (`!isElementOptional`). Value classes are inlined to their
 * underlying type. A sealed hierarchy becomes an object with a string `type` discriminator (required) and the
 * union of the subclasses' properties (all optional), the closest `SchemaDefinition` can express.
 * No `outputSchema` is emitted: the tool result envelope is our own convention, not part of the MCP input.
 */
object ToolSchemaGenerator {
    private val json = Json { prettyPrint = true; prettyPrintIndent = "  " }

    /** The four Gateway tools and their input serializers: the agent's whole tool surface. */
    private val inputs: Map<ToolName, KSerializer<*>> = mapOf(
        ToolName.VALIDATE_QUESTION_STRUCTURE to ValidateQuestionStructureInput.serializer(),
        ToolName.REVIEW_QUESTION to ReviewQuestionInput.serializer(),
        ToolName.FETCH_REFERENCE_CHUNK to FetchReferenceChunkInput.serializer(),
        ToolName.REVALIDATE_CORRECTED_QUESTION to RevalidateCorrectedQuestionInput.serializer(),
    )

    private val descriptions: Map<ToolName, String> = mapOf(
        ToolName.VALIDATE_QUESTION_STRUCTURE to
            "Deterministic structural check of the original question of the given inspection. No model call. Returns every violation.",
        ToolName.REVIEW_QUESTION to
            "Seven-dimension quality review of the original question of the given inspection, with its exam context.",
        ToolName.FETCH_REFERENCE_CHUNK to
            "Return one reference chunk of the current inspection by its inspection id and chunk id.",
        ToolName.REVALIDATE_CORRECTED_QUESTION to
            "Structural check plus full review of a complete proposed corrected question.",
    )

    /** The tool's wire name, as the agent and the policy see it. */
    fun wireName(tool: ToolName): String = tool.name.lowercase()

    /** Tool definitions keyed by tool, in declaration order. */
    fun definitions(): Map<ToolName, JsonObject> = ToolName.entries.associateWith { definition(it) }

    fun definition(tool: ToolName): JsonObject {
        val serializer = checkNotNull(inputs[tool]) { "No input serializer registered for $tool" }
        val description = checkNotNull(descriptions[tool]) { "No description registered for $tool" }
        return buildJsonObject {
            put("name", wireName(tool))
            put("description", description)
            put("inputSchema", schemaOf(serializer.descriptor))
        }
    }

    /** Pretty-printed JSON with a trailing newline, so regenerating is byte-stable. */
    fun render(tool: ToolName): String = json.encodeToString(JsonObject.serializer(), definition(tool)) + "\n"

    /** Writes `<tool>.json` for every tool into [directory], creating it if needed. */
    fun writeAll(directory: Path) {
        Files.createDirectories(directory)
        ToolName.entries.forEach { directory.resolve("${wireName(it)}.json").writeText(render(it)) }
    }

    @OptIn(ExperimentalSerializationApi::class)
    fun schemaOf(descriptor: SerialDescriptor, depth: Int = 0): JsonObject {
        check(depth <= MAX_DEPTH) { "Schema nesting exceeds $MAX_DEPTH at ${descriptor.serialName}; recursive type?" }
        if (descriptor.isInline) return schemaOf(descriptor.getElementDescriptor(0), depth + 1)
        return when (val kind = descriptor.kind) {
            PrimitiveKind.STRING, PrimitiveKind.CHAR -> typed("string")
            PrimitiveKind.BOOLEAN -> typed("boolean")
            PrimitiveKind.BYTE, PrimitiveKind.SHORT, PrimitiveKind.INT, PrimitiveKind.LONG -> typed("integer")
            PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE -> typed("number")
            SerialKind.ENUM -> buildJsonObject {
                put("type", "string")
                put("description", "One of: " + descriptor.elementNames.joinToString(", "))
            }
            StructureKind.LIST -> buildJsonObject {
                put("type", "array")
                put("items", schemaOf(descriptor.getElementDescriptor(0), depth + 1))
            }
            StructureKind.MAP -> typed("object")
            StructureKind.CLASS, StructureKind.OBJECT -> classSchema(descriptor, depth)
            PolymorphicKind.SEALED -> sealedSchema(descriptor, depth)
            else -> error("Unsupported serial kind $kind at ${descriptor.serialName}")
        }
    }

    private fun typed(type: String): JsonObject = buildJsonObject { put("type", type) }

    @OptIn(ExperimentalSerializationApi::class)
    private fun classSchema(descriptor: SerialDescriptor, depth: Int): JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            descriptor.elementNames.forEachIndexed { index, name ->
                put(name, schemaOf(descriptor.getElementDescriptor(index), depth + 1))
            }
        }
        val required = descriptor.elementNames.filterIndexed { index, _ -> !descriptor.isElementOptional(index) }
        if (required.isNotEmpty()) put("required", JsonArray(required.map { JsonPrimitive(it) }))
    }

    /** `type` discriminator plus the union of every subclass's properties, all optional. */
    @OptIn(ExperimentalSerializationApi::class)
    private fun sealedSchema(descriptor: SerialDescriptor, depth: Int): JsonObject {
        val subclasses = descriptor.getElementDescriptor(1)
        val merged = linkedMapOf<String, JsonElement>()
        for (i in 0 until subclasses.elementsCount) {
            val sub = schemaOf(subclasses.getElementDescriptor(i), depth + 1)
            (sub["properties"] as? JsonObject)?.forEach { (name, schema) -> merged.putIfAbsent(name, schema) }
        }
        return buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                put("type", buildJsonObject {
                    put("type", "string")
                    put("description", "One of: " + (0 until subclasses.elementsCount)
                        .joinToString(", ") { subclasses.getElementName(it) })
                })
                merged.forEach { (name, schema) -> put(name, schema) }
            }
            put("required", JsonArray(listOf(JsonPrimitive("type"))))
        }
    }

    private const val MAX_DEPTH = 16
}

/** Gradle entry point: `generateToolSchemas` passes the output directory as the only argument. */
fun main(args: Array<String>) {
    require(args.size == 1) { "Usage: ToolSchemaGeneratorKt <output-directory>" }
    ToolSchemaGenerator.writeAll(Path.of(args[0]))
}
