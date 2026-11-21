package nl.vintik.examspector.agent.application.decision

import nl.vintik.examspector.agent.domain.model.Finding

/**
 * Immutable collector of [Finding]s for one inspection (Req 5.8). [add] returns a new ledger; the
 * receiver is never changed. Pure Kotlin.
 */
class FindingLedger private constructor(private val entries: List<Finding>) {
    constructor() : this(emptyList())

    fun add(finding: Finding): FindingLedger = FindingLedger(entries + finding)

    /** Every finding recorded so far, in insertion order. */
    fun all(): List<Finding> = entries

    /** Findings not resolved, in insertion order. */
    fun unresolved(): List<Finding> = entries.filterNot { it.resolved }
}
