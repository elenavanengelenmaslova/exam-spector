package nl.vintik.examspector.eval.judge

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest

/** The three overall labels a judge may return, and the label of each single criterion. */
enum class JudgeLabel { PASS, FAIL, BORDERLINE }

/** One specific, answerable criterion. Never "is this a good question?". */
@Serializable
data class JudgeCriterion(
    val id: String,
    val title: String,
    val question: String,
    val passWhen: String,
    val failWhen: String,
    val borderlineWhen: String,
) {
    init {
        require(id.matches(ID_PATTERN)) { "Criterion id must be UPPER_SNAKE_CASE: $id" }
        require(listOf(title, question, passWhen, failWhen, borderlineWhen).all { it.isNotBlank() }) { "Criterion $id has a blank field" }
    }

    private companion object {
        val ID_PATTERN = Regex("^[A-Z][A-Z0-9_]*$")
    }
}

/** Definition of one rating-scale label, as the AgentCore categorical scale wants it (label + definition). */
@Serializable
data class JudgeRatingDefinition(val label: String, val definition: String) {
    init {
        require(label.isNotBlank() && label.length <= 100) { "Rating label must be 1..100 characters" }
        require(definition.isNotBlank()) { "Rating definition must not be blank" }
    }
}

/** Fingerprint of the exact rubric file that was loaded. */
data class JudgeRubricFingerprint(val version: String, val sha256: String)

/**
 * A versioned judge rubric (docs/testing.md, Layer 3). Loaded only through [JudgeRubricLoader], which
 * records the content hash and refuses a file whose hash differs from the recorded one, so an edited
 * rubric can never masquerade as its earlier version.
 */
@Serializable
data class JudgeRubric(
    val version: String,
    val summary: String,
    val role: String,
    val untrustedContentNotice: String,
    val criteria: List<JudgeCriterion>,
    val ratingScale: List<JudgeRatingDefinition>,
    val aggregation: String,
) {
    init {
        require(version.matches(Regex("^judge-rubric-v[0-9]+$"))) { "Rubric version must look like judge-rubric-v1: $version" }
        require(criteria.isNotEmpty()) { "A rubric needs criteria" }
        require(criteria.map { it.id }.toSet().size == criteria.size) { "Criterion ids must be unique" }
        require(ratingScale.map { it.label }.toSet() == JudgeLabel.entries.map { it.name }.toSet()) {
            "Rating scale must define exactly ${JudgeLabel.entries.map { it.name }}"
        }
    }

    fun criterion(id: String): JudgeCriterion? = criteria.firstOrNull { it.id == id }

    /**
     * The evaluator instruction text. Built from the criteria so the prose and the structured rubric cannot drift.
     * It carries the single `{context}` placeholder SESSION-level evaluators accept and deliberately no output-format
     * instruction: the service appends its own `reason` then `score` standardisation prompt.
     */
    fun evaluatorInstructions(): String = buildString {
        appendLine(role)
        appendLine()
        appendLine(untrustedContentNotice)
        appendLine()
        appendLine("Judge the repair proposal in the session against each criterion in turn. Decide each criterion from the session evidence only.")
        criteria.forEachIndexed { index, c ->
            appendLine()
            appendLine("Criterion ${index + 1}: ${c.id} - ${c.title}")
            appendLine("Question: ${c.question}")
            appendLine("PASS when: ${c.passWhen}")
            appendLine("FAIL when: ${c.failWhen}")
            appendLine("BORDERLINE when: ${c.borderlineWhen}")
        }
        appendLine()
        appendLine("Overall rating: $aggregation")
        appendLine()
        appendLine("Session:")
        append(CONTEXT_PLACEHOLDER)
    }

    companion object {
        /** The only placeholder the instructions use; valid for SESSION-level LLM-as-a-judge evaluators. */
        const val CONTEXT_PLACEHOLDER = "{context}"
    }
}

/** Raised when a rubric file is missing, malformed, or does not match its recorded hash. */
class JudgeRubricException(message: String) : RuntimeException(message)

/** A loaded rubric together with the hash of the exact bytes it was decoded from. */
data class JudgeRubricLoad(val rubric: JudgeRubric, val fingerprint: JudgeRubricFingerprint)

object JudgeRubricLoader {
    private const val RESOURCE_DIR = "judge"
    private val strictJson = Json { ignoreUnknownKeys = false }

    /** Loads `judge/rubric-<id>.json` (id like `v1`) and verifies it against `judge/rubric-<id>.sha256`. */
    fun load(id: String = "v1"): JudgeRubricLoad {
        val bytes = resource("rubric-$id.json")
        val recorded = String(resource("rubric-$id.sha256")).trim().lowercase()
        val actual = sha256(bytes)
        if (recorded != actual) {
            throw JudgeRubricException("Rubric $id content hash $actual does not match the recorded $recorded: rubrics are immutable, add a new version instead of editing one")
        }
        val rubric = runCatching { strictJson.decodeFromString<JudgeRubric>(String(bytes, Charsets.UTF_8)) }
            .getOrElse { throw JudgeRubricException("Rubric $id does not decode: ${it.message?.lineSequence()?.firstOrNull()}") }
        if (!rubric.version.endsWith("-$id")) throw JudgeRubricException("Rubric file $id declares version ${rubric.version}")
        return JudgeRubricLoad(rubric, JudgeRubricFingerprint(rubric.version, actual))
    }

    /** SHA-256 of the bytes, lower-case hex. Public so a new rubric's hash can be recorded by the same function that checks it. */
    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun resource(name: String): ByteArray =
        (JudgeRubricLoader::class.java.classLoader.getResourceAsStream("$RESOURCE_DIR/$name")
            ?: throw JudgeRubricException("Missing resource $RESOURCE_DIR/$name")).use { it.readBytes() }
}
