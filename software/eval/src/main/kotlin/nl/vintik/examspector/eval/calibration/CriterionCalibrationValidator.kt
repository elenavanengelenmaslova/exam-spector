package nl.vintik.examspector.eval.calibration

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import nl.vintik.examspector.eval.judge.JudgeCriterionLabel
import nl.vintik.examspector.eval.judge.JudgeRubric
import nl.vintik.examspector.eval.scenario.SecretShapes

/**
 * Deterministic rules for the schema-2 calibration set. Local and free. Every message is fixed text plus example ids,
 * criterion ids or rule names: never example content, so a problem list is safe to print.
 *
 * Size is deliberately not checked here: the shipped file starts empty while labels are being added. Whether the set
 * is big enough to measure is decided by the split ([CriterionSplitValidator]) and the run gate.
 */
object CriterionCalibrationValidator {
    const val SCHEMA_VERSION = 2

    /** The criterion whose label is fixed by the supplied/retrieved facts under judge-rubric-v3 (owner decision 2a). */
    const val REFERENCE_CRITERION = "ANSWER_MATCHES_REFERENCE"

    private val ID_PATTERN = Regex("^CAL2-\\d{3}$")
    private val TOKEN_PATTERN = Regex("^[A-Za-z0-9._-]{1,64}$")
    private val SOURCE_PATTERN = Regex("^[A-Za-z0-9._-]{1,128}/[A-Za-z0-9._-]{1,64}$")
    private val VERDICTS = setOf("REPAIRED", "UNRESOLVED", "REVIEW_ONLY")

    /** Credentials, account ids and ARNs, and key material: shared with fixtures, plus session-token and JWT shapes. */
    private val SECRET_SHAPES: Map<String, Regex> = SecretShapes.FIXTURE_SHAPES + mapOf(
        "AWS session token" to Regex("\\bIQoJb3JpZ2luX2Vj[A-Za-z0-9/+=]{8,}"),
        "bearer token" to Regex("(?i)\\bbearer\\s+[A-Za-z0-9._~+/=-]{16,}|\\beyJ[A-Za-z0-9_-]{8,}\\.eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]+"),
    )

    private val encoder = Json

    fun validate(file: CriterionCalibrationFile, labelRubric: JudgeRubric?): List<CalibrationProblem> {
        val problems = mutableListOf<CalibrationProblem>()
        if (file.schemaVersion != SCHEMA_VERSION) {
            problems += CalibrationProblem("set", "schemaVersion must be $SCHEMA_VERSION, was ${file.schemaVersion}")
        }
        if (file.note.isBlank()) problems += CalibrationProblem("set", "note must not be blank")
        if (labelRubric != null && labelRubric.version != file.labelRubric) {
            problems += CalibrationProblem("set", "labelRubric ${file.labelRubric} does not match the loaded ${labelRubric.version}")
        }
        file.examples.groupBy { it.id }.filterValues { it.size > 1 }.keys.sorted().forEach {
            problems += CalibrationProblem(it, "duplicate id")
        }
        file.examples.groupBy { it.source }.filterValues { it.size > 1 }.values.forEach { group ->
            problems += CalibrationProblem(group.joinToString(",") { it.id }, "the same source run output is labelled more than once")
        }
        file.examples.forEach { problems += validate(it, labelRubric) }
        return problems
    }

    fun validate(e: CriterionCalibrationExample, labelRubric: JudgeRubric?): List<CalibrationProblem> {
        val problems = mutableListOf<CalibrationProblem>()
        fun add(message: String) { problems += CalibrationProblem(e.id, message) }
        checkIdentity(e, ::add)
        checkRequestAndResponse(e, ::add)
        checkChunks(e, ::add)
        if (labelRubric != null) checkLabels(e, labelRubric, ::add)
        checkProvenance(e, labelRubric, ::add)
        val text = encoder.encodeToString(CriterionCalibrationExample.serializer(), e)
        SECRET_SHAPES.filterValues { it.containsMatchIn(text) }.keys.forEach { add("possible secret or account identifier ($it)") }
        return problems
    }

    private fun checkIdentity(e: CriterionCalibrationExample, add: (String) -> Unit) {
        if (!ID_PATTERN.matches(e.id)) add("id must look like CAL2-001")
        if (!TOKEN_PATTERN.matches(e.sourceQuestionId)) add("sourceQuestionId must be 1..64 characters from A-Z, a-z, 0-9, '.', '_' and '-'")
        if (!SOURCE_PATTERN.matches(e.source)) {
            add("source must look like <run tag>/<question id>, e.g. calq-20261128T184656Z/CQ-14")
        } else if (e.source.substringAfterLast('/') != e.sourceQuestionId) {
            add("source must end with /<sourceQuestionId>")
        }
    }

    private fun checkRequestAndResponse(e: CriterionCalibrationExample, add: (String) -> Unit) {
        val stem = (e.request["stem"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        if (stem.isNullOrBlank()) add("request must carry a non-blank stem")
        if (((e.request["options"] as? JsonArray)?.size ?: 0) < 2) add("request must carry at least two options")
        if ((e.request["format"] as? JsonPrimitive)?.contentOrNull.isNullOrBlank()) add("request must carry a format")
        val status = (e.response["status"] as? JsonPrimitive)?.contentOrNull
        if (status != "COMPLETED") add("response must be a COMPLETED inspection, was ${status ?: "absent"}")
        if (e.verdict !in VERDICTS) add("response report must carry a verdict in $VERDICTS")
    }

    private fun checkChunks(e: CriterionCalibrationExample, add: (String) -> Unit) {
        val requested = e.requestChunks()
        if (e.suppliedChunkIds.toSet().size != e.suppliedChunkIds.size) add("suppliedChunkIds repeats an id")
        if (e.suppliedChunkIds.toSet() != requested.keys) add("suppliedChunkIds must be exactly the chunk ids of the request's referenceChunks")
        val retrievedIds = e.retrievedChunks.map { it.chunkId }
        if (retrievedIds.toSet().size != retrievedIds.size) add("retrievedChunks repeats an id")
        e.retrievedChunks.forEach { chunk ->
            when {
                chunk.chunkId !in e.suppliedChunkIds -> add("retrieved chunk ${chunk.chunkId} was not supplied: a failed fetch is not a retrieval")
                requested[chunk.chunkId] != chunk.text -> add("retrieved chunk ${chunk.chunkId} text differs from the text submitted in the request")
            }
        }
    }

    private fun checkLabels(e: CriterionCalibrationExample, rubric: JudgeRubric, add: (String) -> Unit) {
        val ids = rubric.criteria.map { it.id }
        (ids - e.criterionLabels.keys).forEach { add("no label for criterion $it") }
        (e.criterionLabels.keys - ids.toSet()).sorted().forEach { add("label for unknown criterion $it") }
        e.criterionLabels.forEach { (criterionId, entry) ->
            if (entry.reason.isBlank()) add("reason for $criterionId is blank")
            if (entry.reason.lines().size > 1) add("reason for $criterionId must be one line")
            if (entry.label == JudgeCriterionLabel.NOT_APPLICABLE && rubric.criterion(criterionId)?.allowsNotApplicable == false) {
                add("$criterionId may not be NOT_APPLICABLE under ${rubric.version}")
            }
        }
        if (e.criterionLabels.isNotEmpty() && e.derivedOverall == null) add("every criterion is NOT_APPLICABLE: no overall label can be derived")
        checkReferenceRule(e, rubric, add)
    }

    /**
     * judge-rubric-v3, ANSWER_MATCHES_REFERENCE: NOT_APPLICABLE exactly when nothing was supplied, BORDERLINE when
     * material was supplied but never retrieved. Checked only under a rubric that allows NOT_APPLICABLE for it.
     * A mismatch is reported for the labeller to correct; a label is never changed by code.
     */
    private fun checkReferenceRule(e: CriterionCalibrationExample, rubric: JudgeRubric, add: (String) -> Unit) {
        if (rubric.criterion(REFERENCE_CRITERION)?.allowsNotApplicable != true) return
        val label = e.criterionLabels[REFERENCE_CRITERION]?.label ?: return
        when {
            e.suppliedChunkIds.isEmpty() && label != JudgeCriterionLabel.NOT_APPLICABLE ->
                add("$REFERENCE_CRITERION must be NOT_APPLICABLE when no reference material was supplied")
            e.suppliedChunkIds.isNotEmpty() && e.retrievedChunks.isEmpty() && label != JudgeCriterionLabel.BORDERLINE ->
                add("$REFERENCE_CRITERION must be BORDERLINE when material was supplied but never retrieved")
            e.retrievedChunks.isNotEmpty() && label == JudgeCriterionLabel.NOT_APPLICABLE ->
                add("$REFERENCE_CRITERION cannot be NOT_APPLICABLE when chunks were retrieved")
        }
    }

    private fun checkProvenance(e: CriterionCalibrationExample, rubric: JudgeRubric?, add: (String) -> Unit) {
        val p = e.provenance
        if (p.reviewed && p.reviewedBy != LabelProvenance.OWNER) add("reviewed=true requires reviewedBy=\"${LabelProvenance.OWNER}\"")
        if (!p.reviewed && p.reviewedBy != null) add("reviewedBy must be null while reviewed=false")
        if (p.draftedBy == LabelDraftedBy.HUMAN && !p.reviewed) add("a HUMAN draft is the owner's own labelling: it needs reviewed=true")
        if (p.draftedBy == LabelDraftedBy.HUMAN && p.changedByReviewer) add("a HUMAN draft cannot be changed by its own review")
        if (p.changedByReviewer && !p.reviewed) add("changedByReviewer=true requires reviewed=true")
        if (p.changedByReviewer && p.changedCriteria.isEmpty()) add("changedByReviewer=true requires the changed criteria")
        if (!p.changedByReviewer && p.changedCriteria.isNotEmpty()) add("changedCriteria must be empty while changedByReviewer=false")
        if (p.changedCriteria.toSet().size != p.changedCriteria.size) add("changedCriteria repeats a criterion")
        rubric?.let { r ->
            (p.changedCriteria.toSet() - r.criteria.map { it.id }.toSet()).sorted().forEach { add("changedCriteria names unknown criterion $it") }
        }
    }
}
