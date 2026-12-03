package nl.vintik.examspector.eval.calibration

/**
 * The fresh AI-exam calibration set (2026-12-01): real outputs never seen by the judge, labelled per criterion.
 * Measured with `EVAL_CALIBRATION_SET=fresh-ai`; separate from the frozen v2 set and its split.
 */
object FreshAiCalibration {
    const val RESOURCE = "calibration/examples-fresh-ai.json"
    const val SET_NAME = "fresh-ai"
}
