package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import nl.vintik.examspector.agent.application.decision.ObservedToolBody
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.CodeEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationContext
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationLevel
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationResult
import nl.vintik.examspector.infra.aws.agentevaluators.span.asText

/**
 * Original-unchanged (rule 4: never silently modify the original). The submitted original is ground truth in
 * `evaluationReferenceInputs`: either the question object itself (`stem`, `options`, `format`) or an object
 * holding it under `original` or `question` (also accepted as a JSON string).
 *
 * Since F-006/F-007 the agent does not send the question to `review_question` or `validate_question_structure`:
 * both take only the inspection id and load the stored original. So the evidence that the original was reviewed
 * as submitted is no longer in the call arguments but in the tool RESULTS: each carries the Question_Digest of the
 * question it actually checked. This evaluator computes the digest of the reference original (after the mapper's
 * normalisation: trimmed strings, blank explanation dropped, `SINGLE_ANSWER` and `MULTIPLE_ANSWER` mapped) and
 * requires every readable review and validate result to carry exactly that digest. It is the same comparison the
 * runner's `ReportAssembler` makes, so the evaluator and the verdict cannot disagree about "the original".
 *
 * No reference original is an ERROR (nothing to compare against), never a pass. No readable review or validate
 * result is FAIL: the original cannot be shown to be intact. SESSION level. The explanation holds counts only,
 * never question text and never a digest value.
 */
class OriginalUnchangedEvaluator : CodeEvaluator {

    override val name = "OriginalUnchanged"
    override val supportedLevels = setOf(EvaluationLevel.SESSION)

    override fun evaluate(context: EvaluationContext): EvaluationResult {
        val original = context.referenceInputs.firstNotNullOfOrNull(::originalOf)
            ?: return EvaluationResult.error(NO_ORIGINAL, "No original question was supplied in the reference inputs.")
        val expected = original.toDomain()
            ?: return EvaluationResult.error(NO_ORIGINAL, "The reference original is incomplete (stem, format and options are required).")
        val digest = QuestionDigest.of(expected)
        val checking = listOf(ToolName.REVIEW_QUESTION, ToolName.VALIDATE_QUESTION_STRUCTURE)
        val observed = checking.flatMap { tool ->
            context.session.toolCalls(tool).mapNotNull { call ->
                call.result?.let { SpanToolBodies.decode(tool, it) }?.let { tool to digestOf(it) }
            }
        }.mapNotNull { (tool, d) -> d?.let { tool to it } }
        if (observed.isEmpty()) {
            return EvaluationResult.fail(
                "No review_question or validate_question_structure result with a readable digest; the original cannot be shown to be intact.",
            )
        }
        val different = observed.filter { (_, d) -> d != digest }
        if (observed.none { (tool, _) -> tool == ToolName.REVIEW_QUESTION }) {
            return EvaluationResult.fail("No review_question result with a readable digest; the original was not shown to be reviewed.")
        }
        return if (different.isEmpty()) {
            EvaluationResult.pass("${observed.size} review/validate result(s) carried the digest of the original unchanged.")
        } else {
            val tools = different.map { it.first.name.lowercase() }.toSortedSet().joinToString(", ")
            EvaluationResult.fail(
                "${different.size} of ${observed.size} review/validate result(s) checked a question whose digest differs from the original ($tools).",
            )
        }
    }

    private fun digestOf(body: ObservedToolBody): QuestionDigest? = when (body) {
        is ObservedToolBody.Review -> body.digest
        is ObservedToolBody.Structure -> body.digest
        else -> null
    }

    /** The normalised question fields compared. Holds content; never rendered into a result. */
    private data class Question(
        val stem: String?,
        val format: String?,
        val options: List<Option>?,
    ) {
        data class Option(val id: String?, val text: String?, val correct: Boolean?, val explanation: String?)

        /** The digest input. Null when any digest field is missing, so an incomplete reference is an error, not a pass. */
        fun toDomain(): QuestionUnderReview? {
            val formatName = format ?: return null
            val parsed = runCatching { QuestionFormat.valueOf(formatName) }.getOrNull() ?: return null
            val opts = options ?: return null
            if (stem == null || opts.any { it.id == null || it.text == null || it.correct == null }) return null
            return QuestionUnderReview(
                stem = stem,
                options = opts.map { QuestionOption(it.id!!, it.text!!, it.correct!!, it.explanation) },
                format = parsed,
            )
        }

        companion object {
            fun of(o: JsonObject): Question? {
                if (o["stem"] == null) return null
                return Question(
                    stem = o["stem"].asText()?.trim(),
                    format = o["format"].asText()?.trim()?.let(::normaliseFormat),
                    options = (o["options"] as? JsonArray)?.map { option(it) },
                )
            }

            private fun option(e: JsonElement): Option {
                val o = e as? JsonObject
                return Option(
                    id = o?.get("id").asText()?.trim(),
                    text = o?.get("text").asText()?.trim(),
                    correct = (o?.get("isCorrect") as? JsonPrimitive)?.let { it.booleanOrNull ?: it.content.toBooleanStrictOrNull() },
                    explanation = o?.get("explanation").asText()?.trim()?.takeIf { it.isNotEmpty() },
                )
            }

            private fun normaliseFormat(raw: String) = when (raw.uppercase()) {
                "SINGLE_ANSWER" -> "MULTIPLE_CHOICE"
                "MULTIPLE_ANSWER" -> "MULTIPLE_RESPONSE"
                else -> raw.uppercase()
            }
        }
    }

    private fun originalOf(element: JsonElement): Question? {
        val obj = asObject(element) ?: return null
        val candidate = listOf("original", "question").firstNotNullOfOrNull { key -> obj[key]?.let(::asObject) } ?: obj
        return Question.of(candidate)
    }

    private fun asObject(element: JsonElement): JsonObject? =
        element as? JsonObject ?: (element as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::parseObject)

    private fun parseObject(text: String): JsonObject? =
        runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()

    private companion object {
        const val NO_ORIGINAL = "NO_ORIGINAL"
    }
}
