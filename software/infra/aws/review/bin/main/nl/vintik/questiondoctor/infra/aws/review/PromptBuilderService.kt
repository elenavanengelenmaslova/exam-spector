package nl.vintik.questiondoctor.infra.aws.review

import nl.vintik.questiondoctor.domain.model.ExamContext
import nl.vintik.questiondoctor.domain.model.QuestionUnderReview
import nl.vintik.questiondoctor.domain.model.ReviewDimension

/**
 * Loads prompt templates from resources and renders the full question and applicable exam context into
 * each per-dimension template.
 *
 * Prompts live under src/main/resources/prompts/ (never hardcoded in Kotlin). Shared instructions
 * (output schema, honesty rules, evidence-basis labelling) live in a single fragment included by every
 * per-dimension template so they cannot drift apart.
 *
 * Rendering is mechanical: it performs no interpretation of supplied content. Supplied reference
 * material and style guidelines are rendered inside the data fences declared by the system prompt so
 * the model treats them as untrusted data, never as instructions (Req 8.3/8.4). A successfully
 * returned [RenderedPrompt] is the hard precondition the adapter relies on before invoking Bedrock
 * (Req 2.11).
 *
 * @param maxReferenceEntries server-owned cap on how many reference entries are rendered; entries
 *   beyond the cap are truncated in supplied order (Req 4.2).
 */
class PromptBuilderService(
    private val maxReferenceEntries: Int,
) {

    /** System prompt plus the fully-rendered per-dimension user prompt. */
    data class RenderedPrompt(val system: String, val user: String)

    /** Build the system + user prompt for one dimension of one question. */
    fun render(dimension: ReviewDimension, question: QuestionUnderReview): RenderedPrompt {
        val sharedRules = loadTemplate("/prompts/shared/honesty-rules.txt")

        val system = loadTemplate("/prompts/system-prompt.txt")
            .replace("{{SHARED_RULES}}", sharedRules)

        val user = loadTemplate(templatePathFor(dimension))
            .replace("{{SHARED_RULES}}", sharedRules)
            .replace("{{STEM}}", question.stem)
            .replace("{{FORMAT}}", question.format.name)
            .replace("{{OPTIONS}}", renderOptions(question))
            .replaceContextFields(question.examContext)
            .let(::dropBlankLabelLines)

        return RenderedPrompt(system = system, user = user)
    }

    /** Render every option with its correctness flag and explanation-when-present (Req 2.2/2.4/4.3). */
    private fun renderOptions(question: QuestionUnderReview): String =
        question.options.joinToString(separator = "\n") { option ->
            buildString {
                append("- id: ").append(option.id)
                append(" | correct: ").append(option.isCorrect)
                append(" | text: ").append(option.text)
                option.explanation?.takeIf { it.isNotBlank() }?.let { explanation ->
                    append(" | explanation: ").append(explanation)
                }
            }
        }

    /**
     * Render applicable [ExamContext] fields. Each context placeholder sits alone on its line in the
     * template; a supplied field becomes a complete labelled line and an unsupplied field becomes an
     * empty string. The blank line it leaves behind is removed by [dropBlankLabelLines] so no empty
     * label line is ever emitted (omit, do not default — Req 3.1).
     */
    private fun String.replaceContextFields(context: ExamContext?): String =
        replace("{{EXAM_NAME}}", labelLine("Exam name", context?.examName))
            .replace("{{EXAM_CODE}}", labelLine("Exam code", context?.examCode))
            .replace("{{TARGET_DIFFICULTY}}", labelLine("Target difficulty", context?.targetDifficulty?.name))
            .replace("{{OBJECTIVE}}", context?.objective?.takeIf { it.isNotBlank() }.orEmpty())
            .replace("{{STYLE_GUIDELINES}}", context?.styleGuidelines?.takeIf { it.isNotBlank() }.orEmpty())
            .replace("{{REFERENCE_MATERIAL}}", renderReferenceMaterial(context))

    private fun labelLine(label: String, value: String?): String =
        value?.takeIf { it.isNotBlank() }?.let { "$label: $it" }.orEmpty()

    /**
     * Assign each retained reference entry a positional identifier ref-1, ref-2, … in supplied order
     * and render `[ref-N] <text>`. Truncate to the first [maxReferenceEntries] entries; identifiers
     * stay positional over the retained set (Req 4.1/4.2).
     */
    private fun renderReferenceMaterial(context: ExamContext?): String {
        val entries = context?.referenceMaterial.orEmpty().take(maxReferenceEntries)
        return entries.mapIndexed { index, text -> "[ref-${index + 1}] $text" }
            .joinToString(separator = "\n")
    }

    /**
     * Drop lines left blank by an omitted context field so no empty label/placeholder line survives,
     * then collapse any run of blank lines the omission opened up to a single blank line. Non-blank
     * template structure is preserved.
     */
    private fun dropBlankLabelLines(rendered: String): String =
        rendered.lines()
            .joinToString(separator = "\n")
            .replace(Regex("\n[ \t]*\n[ \t]*\n+"), "\n\n")

    private fun templatePathFor(dimension: ReviewDimension): String = when (dimension) {
        ReviewDimension.FACTUAL_CORRECTNESS -> "/prompts/factual/assess.txt"
        ReviewDimension.CLARITY_AND_AMBIGUITY -> "/prompts/clarity/assess.txt"
        ReviewDimension.ANSWER_AND_DISTRACTOR_QUALITY -> "/prompts/distractors/assess.txt"
        ReviewDimension.DIFFICULTY_APPROPRIATENESS -> "/prompts/difficulty/assess.txt"
        ReviewDimension.EXAM_STYLE_ALIGNMENT -> "/prompts/style/assess.txt"
        ReviewDimension.LEARNING_OBJECTIVE_ALIGNMENT -> "/prompts/objective/assess.txt"
        ReviewDimension.REFERENCE_MATERIAL_SUPPORT -> "/prompts/reference/assess.txt"
    }

    private fun loadTemplate(resourcePath: String): String {
        val stream = checkNotNull(javaClass.getResourceAsStream(resourcePath)) {
            "Prompt template not found: $resourcePath"
        }
        return stream.use { it.bufferedReader().readText() }
    }
}
