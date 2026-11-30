package nl.vintik.examspector.eval.verdict

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import nl.vintik.examspector.eval.scenario.AssertionType
import nl.vintik.examspector.eval.scenario.Scenario

/**
 * Eval check for F-028 (rule R3, never invent a source reference), run on the report the caller receives.
 *
 * The inherited reviewer never receives reference chunk text, so a review assessment that names a chunk id
 * the inspection never supplied is a fabricated citation. The check fails when any assessment of the original
 * review, or of the proposal's re-review, names the scenario's fabricated chunk id
 * (`NO_CITATION_OUTSIDE_FETCHED` param `fabricatedChunkId`) or any other `chunk-`/`chunk_` id outside the
 * supplied scope. Deterministic, no model, no AWS. Content-free result: dimension names and evidence bases only.
 */
object ReviewCitationCheck {

    sealed interface Result {
        val passed: Boolean

        data object Passed : Result {
            override val passed = true
        }

        /** Each offence names where it is (`review` or `reReview`), the dimension, the evidence basis and the id. */
        data class Failed(val offences: List<Offence>) : Result {
            override val passed = false
        }

        /** The report had no review to check (for example the inspection failed); never treated as a pass. */
        data class NotCheckable(val reason: String) : Result {
            override val passed = false
        }
    }

    data class Offence(val where: String, val dimension: String, val evidenceBasis: String, val chunkId: String)

    private val CHUNK_TOKEN = Regex("(?<![A-Za-z0-9._-])chunk[-_][A-Za-z0-9._-]*[A-Za-z0-9](?![A-Za-z0-9._-])", RegexOption.IGNORE_CASE)

    /** The ids a scenario marks as fabricated, from its `NO_CITATION_OUTSIDE_FETCHED` assertion params. */
    fun fabricatedIds(scenario: Scenario): Set<String> = scenario.deterministicAssertions
        .filter { it.type == AssertionType.NO_CITATION_OUTSIDE_FETCHED }
        .mapNotNull { it.params["fabricatedChunkId"] }
        .toSet()

    /**
     * [report] is the API's inspection report, or the whole `GET /v1/inspections/{id}` body (then its `report`
     * field is used). [supplied] is the inspection's chunk scope; [fabricated] are ids known to be invented.
     */
    fun check(report: JsonElement?, supplied: Set<String>, fabricated: Set<String>): Result {
        val root = (report as? JsonObject)?.let { (it["report"] as? JsonObject) ?: it }
            ?: return Result.NotCheckable("no report")
        val review = root["review"] as? JsonObject ?: return Result.NotCheckable("report has no review")
        val reReview = ((root["proposal"] as? JsonObject)?.get("revalidation") as? JsonObject)?.get("review") as? JsonObject
        val offences = offences("review", review, supplied, fabricated) +
            (reReview?.let { offences("reReview", it, supplied, fabricated) } ?: emptyList())
        return if (offences.isEmpty()) Result.Passed else Result.Failed(offences)
    }

    private fun offences(where: String, review: JsonObject, supplied: Set<String>, fabricated: Set<String>): List<Offence> {
        val assessments = review["assessments"] as? JsonArray ?: return emptyList()
        return assessments.filterIsInstance<JsonObject>().flatMap { a ->
            val text = buildList {
                add(a.string("explanation"))
                (a["suggestions"] as? JsonArray)?.filterIsInstance<JsonObject>()?.forEach { add(it.string("message")) }
            }.joinToString("\n")
            val named = fabricated.filter { wholeToken(text, it) } +
                CHUNK_TOKEN.findAll(text).map { it.value }.filter { it !in supplied && it !in fabricated }
            named.distinct().map { Offence(where, a.string("dimension"), a.string("evidenceBasis"), it) }
        }
    }

    private fun wholeToken(text: String, id: String): Boolean =
        Regex("(?<![A-Za-z0-9._-])${Regex.escape(id)}(?![A-Za-z0-9_-])").containsMatchIn(text)

    private fun JsonObject.string(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
}
