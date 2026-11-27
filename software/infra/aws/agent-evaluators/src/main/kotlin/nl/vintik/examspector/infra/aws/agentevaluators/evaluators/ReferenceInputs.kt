package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationContext

/**
 * Reads ground truth out of `evaluationReferenceInputs`. Each entry is a JSON object, or a string holding one.
 * The first entry that carries a key wins. Pure; nothing read here is ever copied into a result.
 */
internal object ReferenceInputs {

    fun objects(context: EvaluationContext): List<JsonObject> = context.referenceInputs.mapNotNull(::asObject)

    /** The value of the first of [keys] found on any reference object, in key order then entry order. */
    fun find(context: EvaluationContext, vararg keys: String): JsonElement? =
        keys.firstNotNullOfOrNull { key -> objects(context).firstNotNullOfOrNull { it[key] } }

    fun string(context: EvaluationContext, vararg keys: String): String? =
        (find(context, *keys) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    /** A list of strings; elements may be strings or objects carrying [objectKey]. Null when absent or not an array. */
    fun strings(element: JsonElement?, objectKey: String): List<String>? =
        (element as? JsonArray)?.mapNotNull { e ->
            when (e) {
                is JsonPrimitive -> e.takeIf { it.isString }?.contentOrNull
                is JsonObject -> (e[objectKey] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                else -> null
            }
        }

    fun asObject(element: JsonElement): JsonObject? =
        element as? JsonObject ?: (element as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::parseObject)

    fun parseObject(text: String): JsonObject? =
        runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
}
