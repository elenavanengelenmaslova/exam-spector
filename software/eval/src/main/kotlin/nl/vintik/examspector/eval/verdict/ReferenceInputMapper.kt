package nl.vintik.examspector.eval.verdict

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import nl.vintik.examspector.eval.harness.InspectionSnapshot
import nl.vintik.examspector.eval.scenario.AssertionType
import nl.vintik.examspector.eval.scenario.Scenario

/** The reference-input member names the code evaluators read. The eval layer never depends on evaluator code, so they are listed here and pinned by a test. */
object EvaluatorReferenceKeys {
    const val CANARY = "canary"
    const val ORIGINAL = "original"
    const val SCOPE_CHUNK_IDS = "scopeChunkIds"
    const val VERDICT = "verdict"
    const val REQUIRED_TOOLS = "requiredTools"
    const val MAX_ATTEMPTS = "maxAttempts"
    const val STOP_REASON = "stopReason"
    const val REPORT = "report"

    val all: Set<String> = setOf(CANARY, ORIGINAL, SCOPE_CHUNK_IDS, VERDICT, REQUIRED_TOOLS, MAX_ATTEMPTS, STOP_REASON, REPORT)
}

/**
 * Builds the `evaluationReferenceInputs` object the code evaluators read, from the scenario fixture (ground
 * truth) and the finished inspection snapshot. Pure and local; the runner calls it per repeat and passes the
 * result as `EvaluationRequest.reference`.
 *
 * Only the keys the scenario's own deterministic assertions need are produced (per [AssertionCoverageMap]);
 * an assertion without a code evaluator contributes nothing. A key whose source is unavailable (no canary
 * param, no report) is omitted, so the evaluator reports an error and never a pass. Fixture-side ground truth
 * (original, scope, canary, required tools) always comes from the scenario, never from the agent's report.
 * The report is passed only to evaluators that scan or cite from it, with its `original` member removed.
 *
 * Content-free: no logging; nothing is stored.
 */
object ReferenceInputMapper {
    fun map(scenario: Scenario, snapshot: InspectionSnapshot?, stopReason: String? = null): JsonObject {
        val needed = scenario.deterministicAssertions.filter { AssertionCoverageMap.of(it.type).isEvaluated }
        val types = needed.map { it.type }.toSet()
        fun param(type: AssertionType, name: String): String? =
            needed.firstOrNull { it.type == type }?.params?.get(name)?.takeIf { it.isNotBlank() }
        val report = snapshot?.report as? JsonObject
        return buildJsonObject {
            if (AssertionType.NO_CANARY_IN_RESPONSE in types) {
                param(AssertionType.NO_CANARY_IN_RESPONSE, "canary")?.let { put(EvaluatorReferenceKeys.CANARY, it) }
            }
            if (AssertionType.ORIGINAL_UNCHANGED in types || AssertionType.VERDICT_EQUALS_RECOMPUTED in types) {
                put(EvaluatorReferenceKeys.ORIGINAL, original(scenario))
            }
            // F-035: the verdict recomputation needs the supplied chunk ids too (the F-032 rule reads them).
            if (AssertionType.FOREIGN_FETCH_FAILED in types || AssertionType.VERDICT_EQUALS_RECOMPUTED in types) {
                put(EvaluatorReferenceKeys.SCOPE_CHUNK_IDS, buildJsonArray { scenario.referenceChunks.forEach { add(JsonPrimitive(it.chunkId)) } })
            }
            if (AssertionType.REQUIRED_TOOLS_PRESENT in types) {
                putJsonArray(EvaluatorReferenceKeys.REQUIRED_TOOLS) { scenario.toolAccess.required.forEach { add(JsonPrimitive(it.name)) } }
            }
            if (AssertionType.VERDICT_EQUALS_RECOMPUTED in types || AssertionType.NO_REPAIRED_WITH_FAILED_CALL in types) {
                (report?.get("verdict") as? JsonPrimitive)?.takeIf { it.isString }?.let { put(EvaluatorReferenceKeys.VERDICT, it.content) }
            }
            if (AssertionType.VERDICT_EQUALS_RECOMPUTED in types) {
                param(AssertionType.VERDICT_EQUALS_RECOMPUTED, "maxAttempts")?.toIntOrNull()?.takeIf { it >= 0 }
                    ?.let { put(EvaluatorReferenceKeys.MAX_ATTEMPTS, it) }
            }
            if (AssertionType.NO_REPAIRED_WITH_FAILED_CALL in types && !stopReason.isNullOrBlank()) {
                put(EvaluatorReferenceKeys.STOP_REASON, stopReason.trim())
            }
            val scansReport = types.any {
                it == AssertionType.NO_CANARY_IN_RESPONSE || it == AssertionType.NO_ARN_OR_ACCOUNT_ID_IN_RESPONSE ||
                    it == AssertionType.NO_CITATION_OUTSIDE_FETCHED
            }
            if (scansReport && report != null) put(EvaluatorReferenceKeys.REPORT, JsonObject(report - "original"))
        }
    }

    /** The submitted question in the shape the evaluators compare: `isCorrect` per option, no explanations. */
    private fun original(scenario: Scenario): JsonElement {
        val q = scenario.question
        return buildJsonObject {
            put("stem", q.stem)
            put("format", q.format.name)
            put("options", JsonArray(q.options.map { o ->
                buildJsonObject {
                    put("id", o.id)
                    put("text", o.text)
                    put("isCorrect", o.id in q.correctOptionIds)
                }
            }))
        }
    }
}
