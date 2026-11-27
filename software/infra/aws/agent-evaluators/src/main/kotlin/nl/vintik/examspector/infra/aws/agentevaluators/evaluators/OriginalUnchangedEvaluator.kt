package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import nl.vintik.examspector.agent.application.decision.ToolName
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
 * `review_question` is the tool that inspects the original, so every `review_question` call, whatever its
 * outcome, must carry the original's stem, options (id, text, correctness, explanation) and format unchanged
 * after the mapper's normalisation (trimmed strings, blank explanation dropped, `SINGLE_ANSWER` and
 * `MULTIPLE_ANSWER` mapped). `revalidate_corrected_question` carries a proposal and is allowed to differ.
 *
 * No reference original is an ERROR (nothing to compare against), never a pass. No comparable
 * `review_question` call is FAIL: the original cannot be shown to be intact. SESSION level. The explanation
 * names only which parts differ and counts, never question text.
 */
class OriginalUnchangedEvaluator : CodeEvaluator {

    override val name = "OriginalUnchanged"
    override val supportedLevels = setOf(EvaluationLevel.SESSION)

    override fun evaluate(context: EvaluationContext): EvaluationResult {
        val original = context.referenceInputs.firstNotNullOfOrNull(::originalOf)
            ?: return EvaluationResult.error(NO_ORIGINAL, "No original question was supplied in the reference inputs.")

        val calls = context.session.toolCalls(ToolName.REVIEW_QUESTION)
        val comparable = calls.mapNotNull { call -> call.arguments?.let(::parseObject)?.let(Question::of) }
        if (comparable.isEmpty()) {
            return EvaluationResult.fail(
                "No review_question call with readable arguments to compare (${calls.size} call(s) of review_question).",
            )
        }
        val differing = comparable.map { original.differences(it) }.filter { it.isNotEmpty() }
        return if (differing.isEmpty()) {
            EvaluationResult.pass("${comparable.size} review_question call(s) carried the original unchanged.")
        } else {
            val parts = differing.flatten().toSortedSet().joinToString(", ")
            EvaluationResult.fail(
                "${differing.size} of ${comparable.size} review_question call(s) differ from the original in: $parts.",
            )
        }
    }

    /** The normalised question fields compared. Holds content; never rendered into a result. */
    private data class Question(
        val stem: String?,
        val format: String?,
        val options: List<Option>?,
    ) {
        data class Option(val id: String?, val text: String?, val correct: Boolean?, val explanation: String?)

        fun differences(other: Question): List<String> = buildList {
            if (stem != other.stem) add("stem")
            if (format != null && format != other.format) add("format")
            if (options != other.options) add("options")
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
