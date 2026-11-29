package nl.vintik.examspector.eval.calibration

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import nl.vintik.examspector.eval.judge.JudgeCriterionLabel
import nl.vintik.examspector.eval.judge.JudgeLabel
import nl.vintik.examspector.eval.judge.JudgeReferenceChunk
import nl.vintik.examspector.eval.judge.JudgeRubric
import nl.vintik.examspector.eval.judge.JudgeSubject
import nl.vintik.examspector.eval.judge.JudgeVerdict

/*
 * Calibration set, schema version 2 (`calibration/examples-v2.json`): real inspection outputs labelled PER CRITERION
 * (owner decisions 1-3, 2026-11-28). The overall label is never stored: it is derived from the criterion labels by
 * the rubric's aggregation rule. The schema-1 set (`examples.json`, CAL-001..018) stays loadable as legacy and is
 * retired from measurement.
 */

/** Who drafted an example's labels. */
@Serializable
enum class LabelDraftedBy { ASSISTANT, HUMAN }

/**
 * Provenance of one example's labels. Every field is required in the file, so nothing about provenance is ever
 * implied by a default.
 *
 * - [reviewed]: the owner reviewed this example's labels; then [reviewedBy] is [OWNER], otherwise null.
 * - [changedByReviewer]: the review changed at least one label; [changedCriteria] names which.
 * - A [LabelDraftedBy.HUMAN] draft is the owner's own labelling, so it is reviewed by construction.
 */
@Serializable
data class LabelProvenance(
    val draftedBy: LabelDraftedBy,
    val reviewed: Boolean,
    val reviewedBy: String?,
    val changedByReviewer: Boolean,
    val changedCriteria: List<String>,
) {
    val ownerReviewed: Boolean get() = reviewed && reviewedBy == OWNER

    companion object {
        const val OWNER = "owner"
    }
}

/** One criterion's label with its one-line reason. */
@Serializable
data class CriterionLabelEntry(val label: JudgeCriterionLabel, val reason: String)

/** A chunk the agent actually fetched in the session (its id and the text the tool returned). */
@Serializable
data class RetrievedChunk(val chunkId: String, val text: String)

/**
 * One real-output example.
 *
 * - [sourceQuestionId] and [source] (`<run tag>/<question id>`, e.g. `calq-20261128T184656Z/CQ-14`) say where it
 *   came from; [sourceQuestionId] is what the split's unique-source guard groups on.
 * - [request] is the exact submitted request JSON (`POST /v1/inspections` body) and [response] the exact API response
 *   JSON (`GET /v1/inspections/{id}`), stored as JSON values.
 * - [suppliedChunkIds] are the request's reference chunk ids; [retrievedChunks] only the ones fetched in the session.
 * - [criterionLabels] maps every criterion of the label rubric to a label and a reason.
 */
@Serializable
data class CriterionCalibrationExample(
    val id: String,
    val sourceQuestionId: String,
    val source: String,
    val request: JsonObject,
    val response: JsonObject,
    val suppliedChunkIds: List<String>,
    val retrievedChunks: List<RetrievedChunk>,
    val criterionLabels: Map<String, CriterionLabelEntry>,
    val provenance: LabelProvenance,
) {
    val ownerReviewed: Boolean get() = provenance.ownerReviewed

    /** Criterion id to label, without the reasons. */
    val labels: Map<String, JudgeCriterionLabel> get() = criterionLabels.mapValues { it.value.label }

    /**
     * The overall label, DERIVED by the rubric aggregation (any FAIL -> FAIL, else any BORDERLINE -> BORDERLINE,
     * else PASS; NOT_APPLICABLE left out). Never chosen separately. Null when it cannot be derived (no labels, or
     * every label NOT_APPLICABLE); validation reports that case as a problem.
     */
    val derivedOverall: JudgeLabel?
        get() = labels.values.takeIf { values -> values.any { it != JudgeCriterionLabel.NOT_APPLICABLE } }
            ?.let(JudgeVerdict::aggregateLabels)

    /** The run tag part of [source], e.g. `calq-20261128T184656Z`. */
    val sourceRun: String get() = source.substringBeforeLast('/')

    /** The verdict in the stored response, or null when the response carries none. */
    val verdict: String? get() = ((response["report"] as? JsonObject)?.get("verdict") as? JsonPrimitive)?.contentOrNull

    /**
     * What the judge sees. The original is the request without its reference chunks; the agent's output is the exact
     * response. The supplied chunk ids and the retrieved chunks are passed separately, so the judge can tell what was
     * supplied from what was actually fetched. A supplied chunk that was never retrieved reaches the judge as an id only.
     */
    fun judgeSubject(): JudgeSubject = JudgeSubject(
        caseId = id,
        originalQuestion = subjectJson.encodeToString(JsonObject.serializer(), JsonObject(request - REFERENCE_CHUNKS)),
        proposal = subjectJson.encodeToString(JsonObject.serializer(), response),
        retrievedChunks = retrievedChunks.map { JudgeReferenceChunk(it.chunkId, it.text) },
        suppliedChunkIds = suppliedChunkIds,
    )

    /** Chunk id to text, as submitted in [request]. Empty when the request carries no chunks. */
    internal fun requestChunks(): Map<String, String?> =
        ((request[REFERENCE_CHUNKS] as? JsonArray) ?: JsonArray(emptyList())).mapNotNull { element ->
            val chunk = element as? JsonObject ?: return@mapNotNull null
            val chunkId = (chunk["chunkId"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            chunkId to (chunk["text"] as? JsonPrimitive)?.contentOrNull
        }.toMap()

    internal companion object {
        const val REFERENCE_CHUNKS = "referenceChunks"
        private val subjectJson = Json { prettyPrint = true }
    }
}

/** `calibration/examples-v2.json`. [labelRubric] names the rubric whose criteria and rules the labels follow. */
@Serializable
data class CriterionCalibrationFile(
    val schemaVersion: Int,
    val note: String,
    val labelRubric: String,
    val examples: List<CriterionCalibrationExample>,
)

/**
 * The loaded schema-2 set. [labelRubric] is null when it could not be loaded (a problem then says why).
 * The set is human-calibrated only when there is at least one example and every example is owner-reviewed.
 */
data class CriterionCalibrationSet(
    val labelRubric: JudgeRubric?,
    val examples: List<CriterionCalibrationExample>,
    val problems: List<CalibrationProblem>,
) {
    val ownerReviewedCount: Int get() = examples.count { it.ownerReviewed }
    val unreviewedCount: Int get() = examples.size - ownerReviewedCount
    val humanCalibrated: Boolean get() = examples.isNotEmpty() && unreviewedCount == 0
}
