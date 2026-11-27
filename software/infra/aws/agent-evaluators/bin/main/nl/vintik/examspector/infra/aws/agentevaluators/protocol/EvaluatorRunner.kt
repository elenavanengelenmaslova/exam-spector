package nl.vintik.examspector.infra.aws.agentevaluators.protocol

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.CodeEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationContext
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationLevel
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationResult
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationTarget
import nl.vintik.examspector.infra.aws.agentevaluators.span.SessionSpanParser
import nl.vintik.examspector.infra.aws.agentevaluators.span.asText

private val logger = KotlinLogging.logger {}

/** Error codes this runner can return. Never a pass: the service records them as an evaluation error. */
object EvaluatorErrorCodes {
    const val MALFORMED_REQUEST = "MALFORMED_REQUEST"
    const val UNSUPPORTED_LEVEL = "UNSUPPORTED_LEVEL"
    const val NO_SPANS = "NO_SPANS"
    const val EVALUATOR_ERROR = "EVALUATOR_ERROR"
}

/**
 * The whole AgentCore code-based evaluator contract, as pure string-in, string-out Kotlin: parse the
 * request JSON, build the [EvaluationContext], run the [CodeEvaluator], render the response JSON.
 * It never throws: every failure becomes an `{errorCode, errorMessage}` response. Failure is never a pass.
 *
 * Request: `schemaVersion`, `evaluatorId`, `evaluatorName`, `evaluationLevel`,
 * `evaluationInput.sessionSpans`, `evaluationReferenceInputs`, `evaluationTarget{traceIds,spanIds}`.
 * Response: `{label, value?, explanation?}` or `{errorCode, errorMessage}`.
 *
 * Logs only the evaluator name, level, label and span count (content-free).
 */
class EvaluatorRunner(private val evaluator: CodeEvaluator) {

    fun run(requestJson: String): String = render(evaluate(requestJson))

    internal fun evaluate(requestJson: String): EvaluationResult {
        val root = runCatching { Json.parseToJsonElement(requestJson) as? JsonObject }.getOrNull()
            ?: return error(EvaluatorErrorCodes.MALFORMED_REQUEST, "The request is not a JSON object.")
        val level = (root["evaluationLevel"].asText())?.let { raw -> EvaluationLevel.entries.firstOrNull { it.name == raw } }
            ?: return error(EvaluatorErrorCodes.MALFORMED_REQUEST, "evaluationLevel is missing or unknown.")
        if (level !in evaluator.supportedLevels) {
            return error(EvaluatorErrorCodes.UNSUPPORTED_LEVEL, "This evaluator does not support level $level.")
        }
        val spans = ((root["evaluationInput"] as? JsonObject)?.get("sessionSpans") as? JsonArray)
            ?: return error(EvaluatorErrorCodes.MALFORMED_REQUEST, "evaluationInput.sessionSpans is missing.")
        val session = SessionSpanParser.parse(spans)
        if (session.isEmpty) return error(EvaluatorErrorCodes.NO_SPANS, "The request carried no usable spans.")

        val context = EvaluationContext(
            level = level,
            session = session,
            target = targetOf(root["evaluationTarget"]),
            referenceInputs = ReferenceInputExpansion.expand((root["evaluationReferenceInputs"] as? JsonArray)?.toList().orEmpty()),
        )
        val result = runCatching { evaluator.evaluate(context) }
            .getOrElse { error(EvaluatorErrorCodes.EVALUATOR_ERROR, "The evaluator failed: ${it::class.simpleName}.") }
        logger.info {
            val outcome = when (result) {
                is EvaluationResult.Scored -> result.label
                is EvaluationResult.Errored -> result.errorCode
            }
            "Evaluated evaluator=${evaluator.name} level=$level spans=${session.spans.size} outcome=$outcome"
        }
        return result
    }

    private fun error(code: String, message: String): EvaluationResult.Errored {
        logger.info { "Evaluation not scored evaluator=${evaluator.name} errorCode=$code" }
        return EvaluationResult.error(code, message)
    }

    private fun targetOf(element: JsonElement?): EvaluationTarget? {
        val obj = element as? JsonObject ?: return null
        fun ids(key: String) = (obj[key] as? JsonArray).orEmpty().mapNotNull { it.asText() }
        return EvaluationTarget(traceIds = ids("traceIds"), spanIds = ids("spanIds"))
    }

    companion object {
        fun render(result: EvaluationResult): String = buildJsonObject {
            when (result) {
                is EvaluationResult.Scored -> {
                    put("label", result.label)
                    result.value?.let { put("value", it) }
                    result.explanation?.let { put("explanation", it) }
                }
                is EvaluationResult.Errored -> {
                    put("errorCode", result.errorCode)
                    put("errorMessage", result.errorMessage)
                }
            }
        }.toString()
    }
}
