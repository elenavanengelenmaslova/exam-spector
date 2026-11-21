package nl.vintik.examspector.agent.domain.model

import kotlinx.serialization.Serializable
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewReport

/** What a screening or bounding step observed. Content-free by construction. */
@Serializable
enum class SecurityFindingKind {
    PROMPT_ATTACK_DETECTED,
    SENSITIVE_OUTPUT_DETECTED,
    SENSITIVE_OUTPUT_WITHHELD,
    SCREENING_UNAVAILABLE,
    FREE_TEXT_TRUNCATED,
}

/**
 * A content-free record of a screening event. [source] is a label only (`question`, `chunk:<index>`,
 * `output:<field>`), never the flagged text. A security finding never changes the verdict.
 */
@Serializable
data class SecurityFinding(
    val kind: SecurityFindingKind,
    val source: String,
) {
    init { require(source.isNotBlank()) { "SecurityFinding source must not be blank" } }
}

/**
 * The finished inspection's report. [diff] is computed in Kotlin by the Runner; [changes] is the agent's
 * stated reasons. [original] is the immutable submitted question, returned unchanged.
 */
@Serializable
data class InspectionReport(
    val verdict: RepairVerdict,
    val review: ReviewReport?,
    val original: QuestionUnderReview,
    val proposal: RepairProposal? = null,
    val diff: QuestionDiff = QuestionDiff(emptyList()),
    val changes: List<QuestionChange> = emptyList(),
    val unresolvedFindings: List<Finding> = emptyList(),
    val securityFindings: List<SecurityFinding> = emptyList(),
    val attempts: Int = 0,
) {
    init { require(attempts >= 0) { "attempts must not be negative" } }
}
