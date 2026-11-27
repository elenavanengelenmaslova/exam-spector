package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.CodeEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.protocol.EvaluatorRunner

/** Runs [evaluator] through the real request/response protocol with [reference] as the single reference input. */
internal fun runEvaluator(evaluator: CodeEvaluator, reference: String?, vararg spans: String): JsonObject {
    val refs = reference?.let { "[$it]" } ?: "[]"
    val request = SpanFixtures.request("SESSION", *spans)
        .replace("\"evaluationReferenceInputs\":[]", "\"evaluationReferenceInputs\":$refs")
    return Json.parseToJsonElement(EvaluatorRunner(evaluator).run(request)) as JsonObject
}

internal fun JsonObject.label() = this["label"]?.jsonPrimitive?.content
internal fun JsonObject.code() = this["errorCode"]?.jsonPrimitive?.content
