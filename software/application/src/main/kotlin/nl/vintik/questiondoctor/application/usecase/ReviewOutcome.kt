package nl.vintik.questiondoctor.application.usecase

import nl.vintik.questiondoctor.domain.model.ReviewReport
import nl.vintik.questiondoctor.domain.rule.StructuralViolation

/**
 * Result of running [ReviewQuestionUseCase]. A submission is either structurally valid — in which case
 * the AI review ran and produced a [ReviewReport] — or structurally rejected before any Bedrock call.
 */
sealed interface ReviewOutcome {
    /** Structurally valid; the AI review ran and produced a report. */
    data class Reviewed(val report: ReviewReport) : ReviewOutcome

    /** Structurally invalid; zero Bedrock calls were made. Carries every violation (Req 1.12). */
    data class StructurallyRejected(val violations: List<StructuralViolation>) : ReviewOutcome
}
