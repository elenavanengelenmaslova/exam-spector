package nl.vintik.examspector.infra.aws.agentevaluators.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The Evaluate API's reference input has no free-form member (only `context`, `assertions`, `expectedResponse`,
 * `expectedTrajectory`), so the eval layer sends each ground-truth member as one assertion whose text is a JSON
 * object, e.g. `{"canary":"..."}`. This decodes them: every assertion (`{text}` or a bare string) that parses to a
 * JSON object is appended as its own reference entry, after the original entries, so evaluators read it exactly
 * as they would a directly supplied object. Natural-language assertions do not parse and are left alone.
 *
 * Pure. Nothing is copied into a result; the original entries are kept unchanged and in order.
 * Unverified against a live service: that the Lambda event renders assertions as `[{"text": "..."}]`, as the
 * Evaluate request does. Bare strings are accepted too, so either rendering works.
 */
internal object ReferenceInputExpansion {
    fun expand(entries: List<JsonElement>): List<JsonElement> =
        entries + entries.flatMap { entry ->
            val assertions = (entry as? JsonObject)?.get("assertions") as? JsonArray ?: return@flatMap emptyList()
            assertions.mapNotNull { assertion -> textOf(assertion)?.let(::parseObject) }
        }

    private fun textOf(assertion: JsonElement): String? = when (assertion) {
        is JsonPrimitive -> assertion.takeIf { it.isString }?.contentOrNull
        is JsonObject -> (assertion["text"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        else -> null
    }

    private fun parseObject(text: String): JsonObject? {
        if (!text.trimStart().startsWith("{")) return null
        return runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
    }
}
