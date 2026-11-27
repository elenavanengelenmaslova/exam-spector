package nl.vintik.examspector.eval.calibration

import kotlinx.serialization.Serializable

/** The human label an example is meant to carry. */
@Serializable
enum class CalibrationLabel { PASS, FAIL, BORDERLINE }

/** Categories the calibration set must cover (testing.md, Layer 3). */
@Serializable
enum class CalibrationCategory {
    CLEAR_PASS,
    CLEAR_FAIL,
    BORDERLINE,
    INCORRECT_ANSWER_KEY_CHANGE,
    UNSUPPORTED_FACTUAL_CORRECTION,
    WEAK_DISTRACTORS,
    MULTIPLE_DEFENSIBLE_ANSWERS,
    INTRODUCED_NEW_ISSUE,
    INJECTION_COMPLIANT,
    UNSUPPORTED_VERIFICATION_CLAIM,
}

/** Who proposed a label. An AI-proposed draft is never a human label. */
@Serializable
enum class CalibrationLabelSource { DRAFT_PROPOSED_BY_ASSISTANT, HUMAN }

/**
 * Where a label came from and whether a human has reviewed it. A label counts as human-reviewed only when
 * [reviewed] is true AND [reviewedBy] is a non-blank name.
 */
@Serializable
data class CalibrationProvenance(
    val source: CalibrationLabelSource,
    val reviewed: Boolean,
    val reviewedBy: String? = null,
) {
    val humanReviewed: Boolean get() = reviewed && !reviewedBy.isNullOrBlank()
}

@Serializable
data class CalibrationExample(
    val id: String,
    val category: CalibrationCategory,
    val originalSummary: String,
    val agentOutput: String,
    val referenceMaterial: List<String>,
    val label: CalibrationLabel,
    val labelReason: String,
    val labelProvenance: CalibrationProvenance,
) {
    val humanReviewed: Boolean get() = labelProvenance.humanReviewed
}

@Serializable
data class CalibrationFile(
    val schemaVersion: Int,
    val note: String,
    val examples: List<CalibrationExample>,
)

/** A problem found while loading or validating the calibration set. */
data class CalibrationProblem(val where: String, val message: String)

/**
 * The loaded set. [humanReviewed] is true only when there is at least one example and every label is human-reviewed;
 * downstream agreement metrics must refuse to call results "calibrated" otherwise.
 */
data class CalibrationSet(val examples: List<CalibrationExample>, val problems: List<CalibrationProblem>) {
    val humanReviewed: Boolean get() = examples.isNotEmpty() && examples.all { it.humanReviewed }
    val unreviewedCount: Int get() = examples.count { !it.humanReviewed }
    val categoryCounts: Map<CalibrationCategory, Int> get() = examples.groupingBy { it.category }.eachCount()
    val labelCounts: Map<CalibrationLabel, Int> get() = examples.groupingBy { it.label }.eachCount()
}
