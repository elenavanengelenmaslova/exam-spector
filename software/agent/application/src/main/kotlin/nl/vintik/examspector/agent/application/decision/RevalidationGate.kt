package nl.vintik.examspector.agent.application.decision

import nl.vintik.examspector.agent.domain.model.RepairProposal
import nl.vintik.examspector.agent.domain.model.StructuralOutcome

/**
 * Admits a proposal as reportable-as-repaired only after a revalidation that ran to the end (Req 5.5).
 *
 * A proposal is admitted only when all of these hold:
 *  - a revalidation result exists,
 *  - it is `complete`,
 *  - its structural outcome is [StructuralOutcome.Valid],
 *  - its full review is present.
 *
 * `RevalidationResult.complete` is documented as "true only when both steps actually ran to the end",
 * but it is a plain flag a caller could set inconsistently. The review is therefore also checked
 * explicitly: a `complete` result without a review is rejected, so no repaired verdict can rest on a
 * missing re-review.
 */
object RevalidationGate {
    fun admits(p: RepairProposal): Boolean {
        val revalidation = p.revalidation ?: return false
        return revalidation.complete &&
            revalidation.structural == StructuralOutcome.Valid &&
            revalidation.review != null
    }
}
