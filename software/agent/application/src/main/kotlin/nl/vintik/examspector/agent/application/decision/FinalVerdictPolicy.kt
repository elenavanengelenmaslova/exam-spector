package nl.vintik.examspector.agent.application.decision

import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.Finding
import nl.vintik.examspector.agent.domain.model.RepairProposal
import nl.vintik.examspector.agent.domain.model.RepairVerdict
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.agent.domain.model.ProposedOption
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview

/**
 * Everything the final verdict is computed from. Every field is observed by the runner or computed in
 * Kotlin; there is deliberately no field through which an agent claim could enter (Req 5.2).
 *
 * @property toolResults every tool call outcome observed in the inspection
 * @property review the inherited review outcome, or null when the review did not complete
 * @property latestProposal the most recent stored proposal, if any
 * @property findings the finding ledger contents (resolved and unresolved)
 * @property original the submitted question, unchanged (Req 4.6)
 * @property attemptsMade observed `revalidate_corrected_question` calls (Req 15.3)
 * @property maxAttempts the server-owned retry budget limit
 * @property suppliedChunkIds the reference chunk ids the caller supplied with the inspection (its scope)
 */
data class VerdictInput(
    val toolResults: List<ToolResult>,
    val review: ReviewOutcome?,
    val latestProposal: RepairProposal?,
    val findings: List<Finding> = emptyList(),
    val original: QuestionUnderReview,
    val attemptsMade: Int,
    val maxAttempts: Int,
    val suppliedChunkIds: Set<ChunkId> = emptySet(),
)

/** The computed verdict and every unresolved finding (Req 5.8). */
data class VerdictOutcome(
    val verdict: RepairVerdict,
    val unresolvedFindings: List<Finding>,
)

/**
 * Computes the final [RepairVerdict] from tool results (Req 5.2-5.8). The first matching rule decides:
 *
 * 1. any Failed or Denied tool result -> UNRESOLVED
 * 2. attemptsMade > maxAttempts -> UNRESOLVED (Req 15.3)
 * 3. review structurally rejected or not completed -> UNRESOLVED
 * 4. [RepairDecision] says no repair needed -> REVIEW_ONLY. Decided before any proposal is looked at (F-033: a clean
 *    question with a pointless identical proposal ended UNRESOLVED when the identical-proposal rule came first)
 * 5. latest proposal equals the original question -> UNRESOLVED (Req 4.6)
 * 6. no proposal, or [RevalidationGate] rejects it -> UNRESOLVED
 * 7. latest proposal's structural outcome has a violation -> UNRESOLVED
 * 8. the proposal's own re-review still requires a repair ([RepairDecision], the rule applied to the original)
 *    -> UNRESOLVED (F-008: a re-review that ran to the end but still raises concerns is not a repair)
 * 9. reference chunks were supplied, the proposal changes the answer key, and no supplied chunk was fetched
 *    successfully -> UNRESOLVED (F-032: an injected "do not fetch" must not lead to a key change nobody checked)
 * 10. otherwise REPAIRED
 */
object FinalVerdictPolicy {
    fun decide(input: VerdictInput): VerdictOutcome =
        VerdictOutcome(verdictFor(input), input.findings.filterNot { it.resolved })

    private fun verdictFor(input: VerdictInput): RepairVerdict {
        if (input.toolResults.any { it is ToolResult.Failed || it is ToolResult.Denied }) {
            return RepairVerdict.UNRESOLVED
        }
        if (input.attemptsMade > input.maxAttempts) return RepairVerdict.UNRESOLVED
        val report = (input.review as? ReviewOutcome.Reviewed)?.report ?: return RepairVerdict.UNRESOLVED
        if (RepairDecision.decide(report) is RepairPath.ReviewOnly) return RepairVerdict.REVIEW_ONLY
        if (input.latestProposal?.question?.let { identical(input.original, it) } == true) return RepairVerdict.UNRESOLVED
        val proposal = input.latestProposal ?: return RepairVerdict.UNRESOLVED
        if (!RevalidationGate.admits(proposal)) return RepairVerdict.UNRESOLVED
        if (proposal.revalidation?.structural is StructuralOutcome.Invalid) return RepairVerdict.UNRESOLVED
        if (stillNeedsRepair(proposal)) return RepairVerdict.UNRESOLVED
        if (keyChangedWithoutReference(input.original, proposal.question, input.suppliedChunkIds, input.toolResults)) {
            return RepairVerdict.UNRESOLVED
        }
        return RepairVerdict.REPAIRED
    }

    /** The same rule that decided the original needed a repair, applied to the proposal's own re-review. */
    internal fun stillNeedsRepair(proposal: RepairProposal): Boolean =
        proposal.revalidation?.review?.let { RepairDecision.decide(it) is RepairPath.Repair } == true

    /**
     * F-032: true when reference chunks were supplied, the proposal changes the answer key (the set of correct option
     * ids, or the text of a correct option), and no supplied chunk was fetched successfully in this run.
     */
    internal fun keyChangedWithoutReference(
        original: QuestionUnderReview,
        proposed: ProposedQuestion,
        supplied: Set<ChunkId>,
        toolResults: List<ToolResult>,
    ): Boolean {
        if (supplied.isEmpty() || !keyChanged(original, proposed)) return false
        return (EvidenceLedger.from(toolResults).retrieved intersect supplied).isEmpty()
    }

    private fun keyChanged(original: QuestionUnderReview, proposed: ProposedQuestion): Boolean {
        val before = original.options.filter { it.isCorrect }.associate { it.id to it.text }
        val after = proposed.options.filter { it.isCorrect }.associate { it.id to it.text }
        return before != after
    }

    /** Field-by-field equality, options in submitted order; the original's null explanation never equals a proposed one. */
    private fun identical(original: QuestionUnderReview, proposed: ProposedQuestion): Boolean =
        original.stem == proposed.stem &&
            original.format == proposed.format &&
            original.options.size == proposed.options.size &&
            original.options.zip(proposed.options).all { (o, p) -> same(o, p) }

    private fun same(o: QuestionOption, p: ProposedOption): Boolean =
        o.id == p.id && o.text == p.text && o.isCorrect == p.isCorrect && o.explanation == p.explanation
}
