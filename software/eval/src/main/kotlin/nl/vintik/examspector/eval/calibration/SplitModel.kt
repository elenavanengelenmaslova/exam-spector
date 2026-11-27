package nl.vintik.examspector.eval.calibration

import kotlinx.serialization.Serializable

/** Which side of the calibration/held-out boundary an example is on. */
@Serializable
enum class SplitName { CALIBRATION, HELD_OUT }

/**
 * `calibration/split.json`. The assignment is stored explicitly (id -> split) and never mutates `examples.json`.
 * [seed], [heldOutFraction] and [algorithm] document how it was generated; [SplitPlanner] must reproduce
 * [assignments] exactly, so a seed or fixture change cannot silently move an example.
 */
@Serializable
data class SplitFile(
    val schemaVersion: Int,
    val note: String,
    val algorithm: String,
    val seed: String,
    val heldOutFraction: Double,
    /** SHA-256 over the sorted example ids: detects an examples.json that gained or lost examples. */
    val idFingerprint: String,
    val assignments: Map<String, SplitName>,
)

data class SplitProblem(val where: String, val message: String)
