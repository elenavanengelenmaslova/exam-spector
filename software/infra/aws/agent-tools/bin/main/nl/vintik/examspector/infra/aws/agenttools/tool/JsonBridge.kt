package nl.vintik.examspector.infra.aws.agenttools.tool

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull

/** The single [Json] configuration for tool arguments and results. */
internal val toolJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

/**
 * Bridges the Lambda runtime's untyped event/response maps and kotlinx.serialization trees.
 *
 * The Java managed runtime hands a handler typed as `Map<String, Any?>` a tree of `Map`, `List`,
 * `String`, `Number`, `Boolean` and `null`; the same shapes are returned to the Gateway.
 */
internal fun Any?.toJsonElement(): JsonElement = when (this) {
    null -> JsonNull
    is JsonElement -> this
    is String -> JsonPrimitive(this)
    is Boolean -> JsonPrimitive(this)
    is Number -> JsonPrimitive(this)
    is Map<*, *> -> JsonObject(
        entries.associate { (key, value) ->
            require(key is String) { "Event map keys must be strings." }
            key to value.toJsonElement()
        },
    )
    is Iterable<*> -> JsonArray(map { it.toJsonElement() })
    else -> throw IllegalArgumentException("Unsupported event value type.")
}

internal fun JsonElement.toPlainValue(): Any? = when (this) {
    is JsonNull -> null
    is JsonObject -> mapValues { (_, value) -> value.toPlainValue() }
    is JsonArray -> map { it.toPlainValue() }
    is JsonPrimitive -> when {
        isString -> content
        booleanOrNull != null -> boolean
        else -> content.toLongOrNull() ?: content.toDouble()
    }
}
