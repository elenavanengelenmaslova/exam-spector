package nl.vintik.examspector.agent.application.decision

/**
 * Bounded repair attempts. The budget is owned by the application, never by the agent (Req 5.7).
 */
data class RepairBudget(val maxAttempts: Int, val attemptsMade: Int = 0) {
    init {
        require(maxAttempts >= 0) { "maxAttempts must be >= 0" }
        require(attemptsMade >= 0) { "attemptsMade must be >= 0" }
    }

    val permitsAnother: Boolean get() = attemptsMade < maxAttempts

    /** Records one attempt. Callers must check [permitsAnother]; consuming past the budget is a bug. */
    fun consume(): RepairBudget {
        check(permitsAnother) { "Repair budget exhausted" }
        return copy(attemptsMade = attemptsMade + 1)
    }
}
