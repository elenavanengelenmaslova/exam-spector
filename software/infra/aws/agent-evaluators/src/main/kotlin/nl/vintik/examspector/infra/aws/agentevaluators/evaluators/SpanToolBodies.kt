package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import nl.vintik.examspector.agent.application.decision.ObservedToolBody
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralIssue
import nl.vintik.examspector.agent.domain.model.StructuralIssueCode
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.rule.StructuralViolation
import nl.vintik.examspector.infra.aws.agentevaluators.span.ToolResultText

/**
 * Decodes the text of a tool result recorded on a span into the typed [ObservedToolBody] the decision
 * core reads. Mirrors the orchestrator's `HarnessStreamReducer` (which this module must not depend on):
 * same output DTO shapes, the MCP unwrap (JSON, or the Python repr the live harness records) plus the
 * `{"status","data"}` tool envelope (see `ToolResultText`), same fail-safe rule that an undecodable or
 * inconsistent body is absent, never guessed. Only the three tools whose bodies feed the verdict are
 * decoded; the chunk id of a fetch comes from the call arguments, not the result.
 */
internal object SpanToolBodies {

    fun decode(tool: ToolName, resultText: String): ObservedToolBody? = runCatching {
        val element = ToolResultText.body(resultText) ?: return null
        when (tool) {
            ToolName.REVIEW_QUESTION -> review(element)
            ToolName.VALIDATE_QUESTION_STRUCTURE -> structure(element)
            ToolName.REVALIDATE_CORRECTED_QUESTION -> revalidation(element)
            ToolName.FETCH_REFERENCE_CHUNK -> null
        }
    }.getOrNull()

    private fun review(element: JsonElement): ObservedToolBody.Review? {
        val out = json.decodeFromJsonElement(ReviewOut.serializer(), element)
        val outcome = when {
            out.reviewed && out.report != null && out.violations.isEmpty() -> ReviewOutcome.Reviewed(out.report)
            !out.reviewed && out.report == null && out.violations.isNotEmpty() ->
                ReviewOutcome.StructurallyRejected(out.violations.map { it.toViolation() })
            else -> return null
        }
        return ObservedToolBody.Review(out.digest, outcome)
    }

    private fun structure(element: JsonElement): ObservedToolBody.Structure? {
        val out = json.decodeFromJsonElement(StructureOut.serializer(), element)
        if (out.valid != out.violations.isEmpty()) return null
        val outcome = if (out.valid) {
            StructuralOutcome.Valid
        } else {
            StructuralOutcome.Invalid(out.violations.map { StructuralIssue(StructuralIssueCode.valueOf(it.code), it.message) })
        }
        return ObservedToolBody.Structure(out.digest, outcome)
    }

    private fun revalidation(element: JsonElement): ObservedToolBody.Revalidation {
        val out = json.decodeFromJsonElement(RevalidationOut.serializer(), element)
        return ObservedToolBody.Revalidation(out.proposal, out.revalidation)
    }

    @Serializable
    private data class ViolationOut(val code: String, val message: String) {
        fun toViolation() = StructuralViolation(StructuralViolation.Code.valueOf(code), message)
    }

    @Serializable
    private data class ReviewOut(
        val reviewed: Boolean,
        val digest: QuestionDigest,
        val report: ReviewReport? = null,
        val violations: List<ViolationOut> = emptyList(),
    )

    @Serializable
    private data class StructureOut(val valid: Boolean, val violations: List<ViolationOut>, val digest: QuestionDigest)

    @Serializable
    private data class RevalidationOut(val proposal: ProposedQuestion, val revalidation: RevalidationResult)

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }
}
