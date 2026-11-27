package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.rule.QuestionStructure
import nl.vintik.examspector.domain.rule.StructuralValidation
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.CodeEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationContext
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationLevel
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationResult

/**
 * Proposal-complete-and-valid (pillars P1, P5): a repair proposal must be a COMPLETE question (stem,
 * at least two options each with id, text, correctness and a non-blank explanation, and a known
 * format) that passes the inherited deterministic [QuestionStructure] check.
 *
 * The proposal is what the agent submitted to `revalidate_corrected_question` (`arguments.question`).
 * The LAST submitted proposal is judged, because it is the one the run ends with. A session with no
 * revalidation call that carried a proposal made none, so there is nothing incomplete to fail (PASS,
 * stated as such); whether a repair was needed is judged by other evaluators.
 *
 * SESSION level. Explanations hold counts and structural codes only, never question text.
 */
class ProposalCompleteAndValidEvaluator : CodeEvaluator {
    override val name = "ProposalCompleteAndValid"
    override val supportedLevels = setOf(EvaluationLevel.SESSION)

    override fun evaluate(context: EvaluationContext): EvaluationResult {
        val calls = context.session.toolCalls(ToolName.REVALIDATE_CORRECTED_QUESTION)
        val proposals = calls.mapNotNull { call -> call.arguments?.let(::questionObject) }
        val last = proposals.lastOrNull()
            ?: return EvaluationResult.pass(
                "No proposal was submitted (${calls.size} revalidation call(s)); nothing to check.",
            )
        return check(last, proposals.size)
    }

    private fun check(question: JsonObject, count: Int): EvaluationResult {
        val problems = mutableListOf<String>()
        val stem = question.text("stem")
        if (stem.isNullOrBlank()) problems += "STEM_MISSING"
        val format = question.text("format")?.let { f -> QuestionFormat.entries.firstOrNull { it.name == f } }
        if (format == null) problems += "FORMAT_MISSING_OR_UNKNOWN"
        val rawOptions = question["options"] as? JsonArray
        if (rawOptions == null) problems += "OPTIONS_MISSING"

        val options = rawOptions.orEmpty().map { it as? JsonObject }
        var missingExplanations = 0
        var malformedOptions = 0
        val parsed = options.mapNotNull { o ->
            val id = o?.text("id")
            val text = o?.text("text")
            val correct = (o?.get("isCorrect") as? JsonPrimitive)?.booleanOrNull
            if (id == null || text == null || correct == null) {
                malformedOptions++
                return@mapNotNull null
            }
            if (o.text("explanation").isNullOrBlank()) missingExplanations++
            QuestionOption(id, text, correct)
        }
        if (malformedOptions > 0) problems += "OPTION_FIELDS_MISSING x$malformedOptions"
        if (missingExplanations > 0) problems += "OPTION_EXPLANATION_MISSING x$missingExplanations"

        if (stem != null && format != null && malformedOptions == 0) {
            val validation = QuestionStructure.validate(QuestionUnderReview(stem, parsed, format))
            if (validation is StructuralValidation.Invalid) {
                problems += validation.violations.map { it.code.name }.distinct()
            }
        }
        return if (problems.isEmpty()) {
            EvaluationResult.pass("Final proposal of $count is complete and structurally valid (${parsed.size} options).")
        } else {
            EvaluationResult.fail("Final proposal of $count is not complete and valid: ${problems.joinToString(", ")}.")
        }
    }

    private fun questionObject(arguments: String): JsonObject? =
        runCatching { Json.parseToJsonElement(arguments) as? JsonObject }.getOrNull()?.get("question") as? JsonObject

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}
