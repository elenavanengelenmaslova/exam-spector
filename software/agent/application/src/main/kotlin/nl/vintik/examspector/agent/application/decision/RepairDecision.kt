package nl.vintik.examspector.agent.application.decision

import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict

/** Whether an inspection needs a repair attempt, and which dimensions triggered it. */
sealed interface RepairPath {
    /** Nothing requires repair; the review is returned and no proposal is made. */
    data object ReviewOnly : RepairPath

    /** At least one dimension requires repair. [dimensions] is non-empty, in report order, distinct. */
    data class Repair(val dimensions: List<ReviewDimension>) : RepairPath {
        init {
            require(dimensions.isNotEmpty()) { "Repair path needs at least one dimension" }
        }
    }
}

/**
 * Decides, from the inherited review report alone, whether a repair is needed (Req 5.6).
 *
 * Repair-triggering verdicts: FAIL, CONCERNS, TOO_EASY, TOO_DIFFICULT.
 * PASS and APPROPRIATE do not trigger repair.
 *
 * INSUFFICIENT_BASIS does not trigger repair on its own: there is no finding to fix, only a
 * judgment that could not be made, and a repair built on no evidence would be a guess. The
 * review report still carries the INSUFFICIENT_BASIS assessment, so the gap stays visible.
 */
object RepairDecision {
    private val repairTriggering: Set<Verdict> =
        setOf(Verdict.FAIL, Verdict.CONCERNS, Verdict.TOO_EASY, Verdict.TOO_DIFFICULT)

    fun decide(report: ReviewReport): RepairPath {
        val dimensions = report.assessments
            .filter { it.verdict in repairTriggering }
            .map { it.dimension }
            .distinct()
        return if (dimensions.isEmpty()) RepairPath.ReviewOnly else RepairPath.Repair(dimensions)
    }
}
