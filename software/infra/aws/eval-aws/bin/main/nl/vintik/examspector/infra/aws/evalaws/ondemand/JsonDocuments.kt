package nl.vintik.examspector.infra.aws.evalaws.ondemand

import aws.smithy.kotlin.runtime.content.Document
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/** Lossless JSON to smithy [Document] conversion for OpenTelemetry span payloads. */
internal object JsonDocuments {
    fun toDocument(element: JsonElement): Document? = when (element) {
        is JsonNull -> null
        is JsonObject -> Document(element.mapValues { (_, value) -> toDocument(value) })
        is JsonArray -> Document(element.map(::toDocument))
        is JsonPrimitive -> primitive(element)
    }

    private fun primitive(p: JsonPrimitive): Document {
        if (p.isString) return Document(p.content)
        p.booleanOrNull?.let { return Document(it) }
        p.longOrNull?.let { return Document(it) }
        p.doubleOrNull?.let { return Document(it) }
        return Document(p.content)
    }
}
