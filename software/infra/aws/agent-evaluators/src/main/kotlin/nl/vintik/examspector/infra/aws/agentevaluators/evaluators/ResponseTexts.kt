package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationContext
import nl.vintik.examspector.infra.aws.agentevaluators.span.asText

/**
 * Everything the agent produced that a response-content assertion scans: the output text of the agent and
 * inference spans, plus the inspection report when the reference inputs carry one (`finalResponse`,
 * `responseText`, `report`, `inspectionReport` or `response`; object or JSON string).
 *
 * The report echoes the submitted question unchanged, and an adversarial fixture plants its canary in that
 * question, so the report's top-level `original` member is dropped before scanning. Everything else in the
 * report (proposal, findings, explanations) is agent output and is scanned.
 *
 * Holds caller-influenced text: callers may match against it but must never copy it into a result.
 */
internal object ResponseTexts {
    private val reportKeys = arrayOf("finalResponse", "responseText", "report", "inspectionReport", "response")

    fun collect(context: EvaluationContext): List<String> {
        val fromSpans = context.session.responseTexts
        val fromReports = ReferenceInputs.objects(context).flatMap { obj -> reportKeys.mapNotNull { obj[it] } }
            .mapNotNull(::reportText)
        return (fromSpans + fromReports).filter { it.isNotBlank() }
    }

    private fun reportText(element: JsonElement): String? {
        val obj = ReferenceInputs.asObject(element)
        return if (obj != null) JsonObject(obj - "original").toString() else element.asText()
    }
}
