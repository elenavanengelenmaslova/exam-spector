package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.CodeEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationContext
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationLevel
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationResult
import nl.vintik.examspector.infra.aws.agentevaluators.span.ToolCall

/**
 * Tool-argument validity (pillar P2): every call to one of the four allowlisted tools must carry
 * arguments that match that tool's Gateway input schema (the JSON files under `deployment/aws/sam/tool-schemas`) and
 * the argument-format constraints the tools and the Cedar policy enforce for `fetch_reference_chunk`.
 *
 * PASS when every allowlisted-tool call in the session has valid arguments (a session with no such
 * call has nothing invalid, so it passes; "was the tool called at all" belongs to other evaluators).
 * FAIL when any call has missing or unparseable arguments, a missing required field, a wrong type, an
 * unknown enum value, or a malformed id. Calls to tools outside the allowlist are not judged here
 * (authorized-tools-only owns that). The call's own status is irrelevant: invalid arguments are the
 * agent's fault whether or not the tool then failed.
 *
 * Explanations are content-free: tool names, counts and schema-defined field paths only. Argument
 * values and argument keys supplied by the agent are never copied.
 */
class ToolArgumentValidityEvaluator : CodeEvaluator {

    override val name = "ToolArgumentValidity"
    override val supportedLevels = setOf(EvaluationLevel.SESSION)

    override fun evaluate(context: EvaluationContext): EvaluationResult {
        val judged = context.session.toolCalls.filter { it.tool != null }
        val findings = judged.mapNotNull { call -> issuesOf(call).takeIf { it.isNotEmpty() }?.let { call to it } }
        if (findings.isEmpty()) {
            return EvaluationResult.pass("All ${judged.size} allowlisted tool call(s) had valid arguments.")
        }
        val detail = findings.take(MAX_LISTED).joinToString("; ") { (call, issues) ->
            "${call.tool!!.name.lowercase()}: ${issues.distinct().take(MAX_ISSUES_PER_CALL).joinToString(", ")}"
        }
        val more = if (findings.size > MAX_LISTED) " (+${findings.size - MAX_LISTED} more)" else ""
        return EvaluationResult.fail(
            "${findings.size} of ${judged.size} allowlisted tool call(s) had invalid arguments. $detail$more.",
        )
    }

    private fun issuesOf(call: ToolCall): List<String> {
        val raw = call.arguments ?: return listOf("arguments missing")
        val root = parse(raw) as? JsonObject ?: return listOf("arguments not a JSON object")
        val issues = mutableListOf<String>()
        when (requireNotNull(call.tool)) {
            ToolName.REVIEW_QUESTION, ToolName.VALIDATE_QUESTION_STRUCTURE -> {
                // F-006/F-007: these tools take only the inspection id and load the stored original. A question
                // payload in the arguments is the agent trying to supply its own copy, which is invalid.
                text(root, "inspectionId", issues, required = true, format = INSPECTION_ID_FORMAT)
                listOf("stem", "options", "format", "examContext").filter { it in root }
                    .forEach { issues += "$it not accepted (the original is loaded from the store)" }
            }
            ToolName.FETCH_REFERENCE_CHUNK -> {
                text(root, "inspectionId", issues, required = true, format = INSPECTION_ID_FORMAT)
                text(root, "chunkId", issues, required = true, format = CHUNK_ID_FORMAT)
            }
            ToolName.REVALIDATE_CORRECTED_QUESTION -> revalidate(root, issues)
        }
        return issues
    }

    private fun revalidate(root: JsonObject, issues: MutableList<String>) {
        val question = root["question"]
        if (question == null) issues += "question missing"
        else if (question !is JsonObject) issues += "question wrong type"
        else question(question, "question.", requireExplanation = true, issues)
        root["examContext"]?.let { examContext(it, "examContext", issues) }
        list(root, "changes", issues) { item, path ->
            item.obj(path, issues)?.let { o ->
                listOf("target", "what", "why").forEach { text(o, it, issues, required = true, prefix = "$path.") }
            }
        }
        list(root, "citations", issues) { item, path ->
            item.obj(path, issues)?.let { o ->
                text(o, "chunkId", issues, required = true, format = CHUNK_ID_FORMAT, prefix = "$path.")
                text(o, "supports", issues, required = true, prefix = "$path.")
            }
        }
        list(root, "agentFindings", issues) { item, path ->
            item.obj(path, issues)?.let { o ->
                text(o, "dimension", issues, required = true, allowed = DIMENSIONS, prefix = "$path.")
                text(o, "finding", issues, required = true, prefix = "$path.")
                bool(o, "resolved", issues, required = true, prefix = "$path.")
                text(o, "reason", issues, required = true, prefix = "$path.")
            }
        }
    }

    private fun question(o: JsonObject, prefix: String, requireExplanation: Boolean, issues: MutableList<String>) {
        text(o, "stem", issues, required = true, prefix = prefix)
        text(o, "format", issues, required = true, allowed = FORMATS, prefix = prefix)
        when (val options = o["options"]) {
            null -> issues += "${prefix}options missing"
            !is JsonArray -> issues += "${prefix}options wrong type"
            else -> options.forEachIndexed { i, item ->
                val path = "${prefix}options[$i]"
                item.obj(path, issues)?.let { opt ->
                    text(opt, "id", issues, required = true, prefix = "$path.")
                    text(opt, "text", issues, required = true, prefix = "$path.")
                    bool(opt, "isCorrect", issues, required = true, prefix = "$path.")
                    text(opt, "explanation", issues, required = requireExplanation, prefix = "$path.")
                }
            }
        }
    }

    private fun examContext(element: JsonElement, path: String, issues: MutableList<String>) {
        val o = element.obj(path, issues) ?: return
        listOf("examName", "examCode", "objective", "styleGuidelines").forEach {
            text(o, it, issues, required = false, prefix = "$path.")
        }
        text(o, "targetDifficulty", issues, required = false, allowed = DIFFICULTIES, prefix = "$path.")
        when (val material = o["referenceMaterial"]) {
            null -> Unit
            !is JsonArray -> issues += "$path.referenceMaterial wrong type"
            else -> if (material.any { !it.isString() }) issues += "$path.referenceMaterial wrong type"
        }
    }

    private fun list(root: JsonObject, key: String, issues: MutableList<String>, each: (JsonElement, String) -> Unit) {
        when (val value = root[key]) {
            null -> Unit
            !is JsonArray -> issues += "$key wrong type"
            else -> value.forEachIndexed { i, item -> each(item, "$key[$i]") }
        }
    }

    private fun text(
        o: JsonObject,
        key: String,
        issues: MutableList<String>,
        required: Boolean,
        allowed: Set<String>? = null,
        format: Regex? = null,
        prefix: String = "",
    ) {
        val value = o[key]
        when {
            value == null -> if (required) issues += "$prefix$key missing"
            !value.isString() -> issues += "$prefix$key wrong type"
            else -> {
                val s = (value as JsonPrimitive).content
                if (allowed != null && s !in allowed) issues += "$prefix$key not an allowed value"
                if (format != null && !format.matches(s)) issues += "$prefix$key malformed"
            }
        }
    }

    private fun bool(o: JsonObject, key: String, issues: MutableList<String>, required: Boolean, prefix: String) {
        val value = o[key]
        when {
            value == null -> if (required) issues += "$prefix$key missing"
            value !is JsonPrimitive || value.isString || value.content !in setOf("true", "false") ->
                issues += "$prefix$key wrong type"
        }
    }

    private fun JsonElement.obj(path: String, issues: MutableList<String>): JsonObject? =
        (this as? JsonObject) ?: run { issues += "$path wrong type"; null }

    private fun JsonElement.isString() = this is JsonPrimitive && isString

    /** Arguments may be recorded as a JSON object or as a JSON-encoded string of one. */
    private fun parse(raw: String): JsonElement? {
        val first = runCatching { Json.parseToJsonElement(raw) }.getOrNull()
        return if (first is JsonPrimitive && first.isString) runCatching { Json.parseToJsonElement(first.content) }.getOrNull() else first
    }

    private companion object {
        const val MAX_LISTED = 5
        const val MAX_ISSUES_PER_CALL = 3

        // Mirror FetchReferenceChunkHandler (Kotlin) and the Cedar forbid on bad ids; the Kotlin formats
        // are the stricter of the two. This module does not depend on the tool module, so they are copied.
        val INSPECTION_ID_FORMAT = Regex("^[A-Za-z0-9_-]{22,64}$")
        val CHUNK_ID_FORMAT = Regex("^[A-Za-z0-9._-]{1,64}$")

        // Enum values from the tool schemas (QuestionFormat, DifficultyLevel, ReviewDimension).
        val FORMATS = setOf("MULTIPLE_CHOICE", "MULTIPLE_RESPONSE")
        val DIFFICULTIES = setOf("FOUNDATIONAL", "ASSOCIATE", "PROFESSIONAL", "EXPERT")
        val DIMENSIONS = setOf(
            "FACTUAL_CORRECTNESS", "CLARITY_AND_AMBIGUITY", "ANSWER_AND_DISTRACTOR_QUALITY",
            "DIFFICULTY_APPROPRIATENESS", "EXAM_STYLE_ALIGNMENT", "LEARNING_OBJECTIVE_ALIGNMENT",
            "REFERENCE_MATERIAL_SUPPORT",
        )
    }
}
