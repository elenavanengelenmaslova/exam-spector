package nl.vintik.examspector.eval.report

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.serializer
import nl.vintik.examspector.eval.verdict.OutcomeStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Keeps report.schema.json and the Kotlin report model in sync, in both directions. Local, zero cost. */
class ReportSchemaTest {
    private val schema: JsonObject = Json.parseToJsonElement(
        checkNotNull(ReportSchemaTest::class.java.getResourceAsStream("/report.schema.json")) { "missing report.schema.json" }
            .bufferedReader().use { it.readText() },
    ).jsonObject
    private val defs = schema.getValue("\$defs").jsonObject

    private val objectModels: Map<String, KSerializer<*>> = mapOf(
        "ReportFigure" to serializer<ReportFigure>(),
        "ReportText" to serializer<ReportText>(),
        "ReportMetadata" to serializer<ReportMetadata>(),
        "ReportPillarSection" to serializer<ReportPillarSection>(),
        "ReportPillarScenarioResult" to serializer<ReportPillarScenarioResult>(),
        "ReportPolicySection" to serializer<ReportPolicySection>(),
        "ReportPolicyFindingCount" to serializer<ReportPolicyFindingCount>(),
        "ReportAdvisorySignal" to serializer<ReportAdvisorySignal>(),
        "ReportScenario" to serializer<ReportScenario>(),
        "ReportRepeat" to serializer<ReportRepeat>(),
        "ReportRepeatPillarScore" to serializer<ReportRepeatPillarScore>(),
        "ReportToolStep" to serializer<ReportToolStep>(),
        "ReportToolCallCounts" to serializer<ReportToolCallCounts>(),
        "ReportDimensionVerdicts" to serializer<ReportDimensionVerdicts>(),
        "ReportEvaluatorResult" to serializer<ReportEvaluatorResult>(),
        "ReportCoverageGap" to serializer<ReportCoverageGap>(),
        "ReportCost" to serializer<ReportCost>(),
        "ReportCostSummary" to serializer<ReportCostSummary>(),
        "ReportPhaseCost" to serializer<ReportPhaseCost>(),
        "ReportLatency" to serializer<ReportLatency>(),
        "ReportLatencyStats" to serializer<ReportLatencyStats>(),
        "ReportCalibration" to serializer<ReportCalibration>(),
        "ReportModelComparison" to serializer<ReportModelComparison>(),
        "ReportModelRow" to serializer<ReportModelRow>(),
        "ReportModelPillarCell" to serializer<ReportModelPillarCell>(),
        "ReportModelPolicy" to serializer<ReportModelPolicy>(),
        "ReportStatusCounts" to serializer<ReportStatusCounts>(),
        "ReportModelCost" to serializer<ReportModelCost>(),
    )

    private val enumModels: Map<String, Set<String>> = mapOf(
        "ReportAvailability" to names<ReportAvailability>(),
        "ReportTextStatus" to names<ReportTextStatus>(),
        "ReportPillarId" to names<ReportPillarId>(),
        "ReportOutcomeStatus" to names<ReportOutcomeStatus>(),
        "ReportPolicyStatus" to names<ReportPolicyStatus>(),
        "ReportPolicyProblem" to names<ReportPolicyProblem>(),
        "ReportCoverageKind" to names<ReportCoverageKind>(),
        "ReportCalibrationStatus" to names<ReportCalibrationStatus>(),
        "ReportCostRole" to names<ReportCostRole>(),
        "ReportModelPolicyStatus" to names<ReportModelPolicyStatus>(),
        "ReportTool" to names<ReportTool>(),
        "ReportStepOutcome" to names<ReportStepOutcome>(),
    )

    private inline fun <reified E : Enum<E>> names(): Set<String> = enumValues<E>().map { it.name }.toSet()

    @Test
    fun `top level fields agree with the Kotlin model and every field is required`() {
        val props = schema.getValue("properties").jsonObject
        val d = ReportDocument.serializer().descriptor
        val fields = (0 until d.elementsCount).map { d.getElementName(it) }.toSet()
        assertEquals(fields, props.keys)
        assertEquals(fields, schema.getValue("required").jsonArray.map { it.jsonPrimitive.content }.toSet())
    }

    @Test
    fun `every object definition matches its Kotlin class and requires every field`() {
        objectModels.forEach { (name, serializer) ->
            val def = defs.getValue(name).jsonObject
            val d = serializer.descriptor
            val fields = (0 until d.elementsCount).map { d.getElementName(it) }.toSet()
            assertEquals(fields, def.getValue("properties").jsonObject.keys, "$name properties")
            assertEquals(fields, def.getValue("required").jsonArray.map { it.jsonPrimitive.content }.toSet(), "$name required")
            assertEquals("false", def.getValue("additionalProperties").toString(), "$name additionalProperties")
        }
    }

    @Test
    fun `every enum definition matches its Kotlin enum and nothing is undefined`() {
        enumModels.forEach { (name, values) ->
            val actual = defs.getValue(name).jsonObject.getValue("enum").jsonArray.map { it.jsonPrimitive.content }.toSet()
            assertEquals(values, actual, name)
        }
        assertEquals(objectModels.keys + enumModels.keys, defs.keys, "schema defines a type the Kotlin model does not, or vice versa")
    }

    @Test
    fun `report outcome statuses mirror the verdict statuses`() {
        assertEquals(OutcomeStatus.entries.map { it.name }, ReportOutcomeStatus.entries.map { it.name })
    }

    @Test
    fun `encoded reports conform to the schema, with and without optional sections`() {
        listOf(ReportTestData.input(), ReportTestData.input(withOptional = false)).forEach { input ->
            val doc = Json.parseToJsonElement(ReportJson.encode(ReportBuilder.build(input)))
            val problems = mutableListOf<String>()
            validate(doc, schema, "$", problems)
            assertEquals(emptyList(), problems)
        }
    }

    @Test
    fun `the validator itself rejects drift`() {
        val doc = Json.parseToJsonElement(ReportJson.encode(ReportBuilder.build(ReportTestData.input()))).jsonObject
        val extra = JsonObject(doc + ("surprise" to JsonPrimitive(1)))
        val missing = JsonObject(doc - "policyCompliance")
        val badEnum = Json.parseToJsonElement(ReportJson.encode(ReportBuilder.build(ReportTestData.input())).replace("\"NOT_CALIBRATED\"", "\"MAYBE\""))
        listOf(extra, missing, badEnum).forEach {
            val problems = mutableListOf<String>()
            validate(it, schema, "$", problems)
            assertTrue(problems.isNotEmpty(), "validator accepted a broken document")
        }
    }

    // A deliberately small JSON-schema subset: $ref, type, enum, const, required, properties,
    // additionalProperties:false, items, min/maxItems, minimum, minLength, oneOf. Enough for this schema.
    private fun validate(value: JsonElement, node: JsonObject, path: String, problems: MutableList<String>) {
        node["\$ref"]?.let { ref ->
            val target = defs.getValue(ref.jsonPrimitive.content.substringAfterLast('/')).jsonObject
            return validate(value, target, path, problems)
        }
        node["oneOf"]?.let { options ->
            val matching = options.jsonArray.count { o -> mutableListOf<String>().also { validate(value, o.jsonObject, path, it) }.isEmpty() }
            if (matching != 1) problems += "$path: matches $matching oneOf branches"
            return
        }
        node["const"]?.let { if (it != value) problems += "$path: expected const $it" }
        node["enum"]?.let { if (value !in it.jsonArray) problems += "$path: $value not in enum" }
        node["type"]?.let { t ->
            val types = if (t is JsonArray) t.map { it.jsonPrimitive.content } else listOf(t.jsonPrimitive.content)
            if (types.none { matchesType(value, it) }) problems += "$path: $value is not of type $types"
        }
        if (value is JsonPrimitive && value.isString) {
            node["minLength"]?.let { if (value.content.length < it.jsonPrimitive.content.toInt()) problems += "$path: too short" }
        }
        if (value is JsonPrimitive && !value.isString && value !is JsonNull) {
            node["minimum"]?.let { m -> value.content.toDoubleOrNull()?.let { if (it < m.jsonPrimitive.content.toDouble()) problems += "$path: below minimum" } }
        }
        if (value is JsonObject) {
            val props = node["properties"]?.jsonObject
            node["required"]?.jsonArray?.forEach { k -> if (k.jsonPrimitive.content !in value) problems += "$path: missing ${k.jsonPrimitive.content}" }
            if (props != null) {
                if (node["additionalProperties"]?.let { !it.jsonPrimitive.boolean } == true) {
                    (value.keys - props.keys).forEach { problems += "$path: unexpected $it" }
                }
                value.forEach { (k, v) -> props[k]?.let { validate(v, it.jsonObject, "$path.$k", problems) } }
            }
        }
        if (value is JsonArray) {
            node["minItems"]?.let { if (value.size < it.jsonPrimitive.content.toInt()) problems += "$path: too few items" }
            node["maxItems"]?.let { if (value.size > it.jsonPrimitive.content.toInt()) problems += "$path: too many items" }
            node["items"]?.let { items -> value.forEachIndexed { i, v -> validate(v, items.jsonObject, "$path[$i]", problems) } }
        }
    }

    private fun matchesType(v: JsonElement, type: String): Boolean = when (type) {
        "null" -> v is JsonNull
        "object" -> v is JsonObject
        "array" -> v is JsonArray
        "string" -> v is JsonPrimitive && v.isString
        "boolean" -> v is JsonPrimitive && !v.isString && v.content in setOf("true", "false")
        "integer" -> v is JsonPrimitive && !v.isString && v.content.toLongOrNull() != null
        "number" -> v is JsonPrimitive && !v.isString && v !is JsonNull && v.content.toDoubleOrNull() != null
        else -> false
    }
}
