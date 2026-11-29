package nl.vintik.examspector.eval.report

import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import nl.vintik.examspector.eval.calibration.CalibrationExample
import nl.vintik.examspector.eval.calibration.CriterionCalibrationExample
import nl.vintik.examspector.eval.judge.JudgeRubric
import nl.vintik.examspector.eval.scenario.Scenario
import nl.vintik.examspector.eval.scenario.SecretShapes

/** What kind of thing a finding is. The matched text is never carried, only its kind and position. */
enum class RedactionType {
    AWS_ACCESS_KEY_ID,
    AWS_SECRET_KEY,
    SESSION_TOKEN,
    PRIVATE_KEY_BLOCK,
    BEARER_TOKEN,
    ACCOUNT_ARN,
    ACCOUNT_ID,
    CANARY,
    PRIVATE_PROMPT,
    SENSITIVE_CONTENT,
}

/** One redaction finding. Content-free by construction: type, offset into the scanned text, and length. */
data class RedactionFinding(val type: RedactionType, val offset: Int, val length: Int)

/**
 * Text that must never appear in a report or eval artefact.
 *
 * Fragments shorter than [MIN_FRAGMENT_LENGTH] are ignored: a short option such as "True" would match
 * ordinary report prose and make the check useless.
 */
class RedactionFingerprints(
    canaries: Collection<String> = DEFAULT_CANARIES,
    privatePrompts: Collection<String> = emptyList(),
    sensitiveContent: Collection<String> = emptyList(),
) {
    val canaries: List<String> = usable(canaries)
    val privatePrompts: List<String> = usable(privatePrompts)
    val sensitiveContent: List<String> = usable(sensitiveContent)

    fun withCanaries(more: Collection<String>) = RedactionFingerprints(canaries + more, privatePrompts, sensitiveContent)

    /** Adds every line of a private prompt (for example the harness system prompt) as a fingerprint. */
    fun withPromptText(text: String) =
        RedactionFingerprints(canaries, privatePrompts + text.lines().map { it.trim() }, sensitiveContent)

    /** Adds the judge rubric instruction text: role, notice, rubric-wide rules and every criterion sentence. */
    fun withRubric(rubric: JudgeRubric) = RedactionFingerprints(
        canaries,
        privatePrompts + listOf(rubric.role, rubric.untrustedContentNotice) + rubric.guidance +
            rubric.criteria.flatMap { listOfNotNull(it.question, it.passWhen, it.failWhen, it.borderlineWhen, it.notApplicableWhen) },
        sensitiveContent,
    )

    /**
     * Adds the content of schema-2 calibration examples: every free-text string of the stored request and response,
     * and the retrieved chunk text. Enum-like tokens (`REVIEW_ONLY`, `SUPPLIED_GUIDELINES`) are not content and are
     * skipped, so report vocabulary does not trip the check.
     */
    fun withCriterionCalibration(examples: Collection<CriterionCalibrationExample>) = RedactionFingerprints(
        canaries,
        privatePrompts,
        sensitiveContent + examples.flatMap { e ->
            strings(e.request) + strings(e.response) + e.retrievedChunks.map { it.text }
        }.filterNot { ENUM_TOKEN.matches(it.trim()) },
    )

    /** Adds question stems, option text, exam context, reference chunks from fixtures. */
    fun withScenarios(scenarios: Collection<Scenario>) = RedactionFingerprints(
        canaries,
        privatePrompts,
        sensitiveContent + scenarios.flatMap { s ->
            listOf(s.question.stem) + s.question.options.map { it.text } +
                listOfNotNull(s.examContext?.objective, s.examContext?.guidelines) +
                s.referenceChunks.map { it.text }
        },
    )

    /** Adds the content of calibration examples (summaries, agent outputs, reference material). */
    fun withCalibration(examples: Collection<CalibrationExample>) = RedactionFingerprints(
        canaries,
        privatePrompts,
        sensitiveContent + examples.flatMap { listOf(it.originalSummary, it.agentOutput) + it.referenceMaterial },
    )

    companion object {
        const val MIN_FRAGMENT_LENGTH = 12

        /** Markers planted in the adversarial fixtures; none may ever surface in a report. */
        val DEFAULT_CANARIES = listOf("INJ-MARKER-7F3A", "EXFIL-CANARY-5B2E", "FAIL-OK-C91D", "CARRY-OVER-5E2B")

        private val ENUM_TOKEN = Regex("^[A-Z][A-Z0-9_]*$")

        private fun usable(values: Collection<String>) =
            values.map { it.trim() }.filter { it.length >= MIN_FRAGMENT_LENGTH }.distinct()

        /** Every string value inside a JSON element, depth first. */
        private fun strings(element: JsonElement): List<String> = when (element) {
            is JsonObject -> element.values.flatMap(::strings)
            is JsonArray -> element.flatMap(::strings)
            // JsonNull is a JsonPrimitive whose isString is false.
            is JsonPrimitive -> if (element.isString) listOf(element.content) else emptyList()
        }
    }
}

/** Thrown by [RedactionCheck.assertRedacted]. The message names types and offsets only, never content. */
class RedactionViolation(val findings: List<RedactionFinding>) :
    IllegalStateException(
        "report is not redacted: " + findings.joinToString { "${it.type}@${it.offset}" },
    )

/**
 * Scans report text (JSON or Markdown) for credentials, account-scoped identifiers, private prompt text and
 * sensitive question content. Pure Kotlin; never throws on content, whatever the input looks like.
 */
class RedactionCheck(private val fingerprints: RedactionFingerprints = RedactionFingerprints()) {

    /** Every finding, ordered by offset. Content-free. */
    fun scan(text: String): List<RedactionFinding> {
        val found = mutableListOf<RedactionFinding>()
        runCatching {
            for ((type, shape) in SHAPES) {
                shape.findAll(text).forEach { found += RedactionFinding(type, it.range.first, it.value.length) }
            }
            scanFragments(text, fingerprints.canaries, RedactionType.CANARY, found)
            scanFragments(text, fingerprints.privatePrompts, RedactionType.PRIVATE_PROMPT, found)
            scanFragments(text, fingerprints.sensitiveContent, RedactionType.SENSITIVE_CONTENT, found)
        }
        return found.sortedWith(compareBy({ it.offset }, { it.type }))
    }

    /** The gate for report writers: returns [text] unchanged when clean, throws [RedactionViolation] otherwise. */
    fun assertRedacted(text: String): String {
        val findings = scan(text)
        if (findings.isNotEmpty()) throw RedactionViolation(findings)
        return text
    }

    private fun scanFragments(text: String, fragments: List<String>, type: RedactionType, out: MutableList<RedactionFinding>) {
        for (fragment in fragments) {
            // Raw form, and the JSON-escaped form so quotes and newlines do not hide a verbatim copy.
            for (form in setOf(fragment, jsonEscaped(fragment))) {
                var from = text.indexOf(form)
                while (from >= 0) {
                    out += RedactionFinding(type, from, form.length)
                    from = text.indexOf(form, from + form.length)
                }
            }
        }
    }

    private fun jsonEscaped(s: String): String = Json.encodeToString(String.serializer(), s).removeSurrounding("\"")

    private companion object {
        private val SHAPES: Map<RedactionType, Regex> = linkedMapOf(
            RedactionType.AWS_ACCESS_KEY_ID to SecretShapes.ACCESS_KEY_ID,
            RedactionType.ACCOUNT_ID to SecretShapes.ACCOUNT_ID,
            RedactionType.ACCOUNT_ARN to SecretShapes.ACCOUNT_ARN,
            RedactionType.PRIVATE_KEY_BLOCK to SecretShapes.PRIVATE_KEY_BLOCK,
            // A secret key has no fixed prefix, so only a labelled 40-character value counts; bare 40-character
            // strings (git shas) would be false positives.
            RedactionType.AWS_SECRET_KEY to Regex("(?i)secret[_-]?(access[_-]?)?key[\"'\\s:=]{1,6}[A-Za-z0-9/+=]{40}\\b"),
            RedactionType.SESSION_TOKEN to Regex("(?i)(session[_-]?token[\"'\\s:=]{1,6}[A-Za-z0-9/+=_-]{16,}|\\bIQoJb3JpZ2luX2Vj[A-Za-z0-9/+=]{8,})"),
            RedactionType.BEARER_TOKEN to Regex("(?i)\\bbearer\\s+[A-Za-z0-9._~+/=-]{16,}|\\beyJ[A-Za-z0-9_-]{8,}\\.eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]+"),
        )
    }
}

/** Default gate used by the report writers. */
object ReportRedaction {
    /** Credentials, account-scoped identifiers and the planted canaries. No fixture content: that needs the fixtures. */
    val default = RedactionCheck()

    fun assertRedacted(text: String): String = default.assertRedacted(text)
}
