package nl.vintik.examspector.agent.domain.model

import kotlinx.serialization.Serializable
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.rule.StructuralValidation
import nl.vintik.examspector.domain.rule.StructuralViolation

/**
 * A proposed correction: the complete [question], what changed and why, the cited evidence, and the
 * revalidation result once one exists. The original question is never part of this type; it is
 * immutable input and is returned unchanged next to the proposal.
 */
@Serializable
data class RepairProposal(
    val proposalId: ProposalId,
    val question: ProposedQuestion,
    val diff: QuestionDiff,
    val citations: List<EvidenceCitation> = emptyList(),
    val revalidation: RevalidationResult? = null,
)

/**
 * Result of revalidating a proposal: the structural outcome plus the full review. [complete] is true
 * only when both steps actually ran to the end.
 */
@Serializable
data class RevalidationResult(
    val structural: StructuralOutcome,
    val review: ReviewReport?,
    val complete: Boolean,
)

/** Serializable mirror of the inherited [StructuralValidation], which is left unmodified. */
@Serializable
sealed interface StructuralOutcome {
    @Serializable
    data object Valid : StructuralOutcome

    @Serializable
    data class Invalid(val violations: List<StructuralIssue>) : StructuralOutcome {
        init { require(violations.isNotEmpty()) { "Invalid must carry at least one violation" } }
    }

    companion object {
        /** Maps the inherited validation result onto its serializable mirror. */
        fun from(validation: StructuralValidation): StructuralOutcome = when (validation) {
            StructuralValidation.Valid -> Valid
            is StructuralValidation.Invalid ->
                Invalid(validation.violations.map { StructuralIssue(StructuralIssueCode.valueOf(it.code.name), it.message) })
        }
    }
}

/** One structural problem, mirroring [StructuralViolation]. */
@Serializable
data class StructuralIssue(
    val code: StructuralIssueCode,
    val message: String,
)

/** Mirror of [StructuralViolation.Code]; a test keeps the two in step. */
@Serializable
enum class StructuralIssueCode {
    STEM_BLANK,
    TOO_FEW_OPTIONS,
    MULTIPLE_CHOICE_NOT_ONE_CORRECT,
    MULTIPLE_RESPONSE_UNDER_TWO_CORRECT,
    OPTION_ID_BLANK,
    DUPLICATE_OPTION_ID,
    OPTION_TEXT_BLANK,
    DUPLICATE_OPTION_TEXT,
}
