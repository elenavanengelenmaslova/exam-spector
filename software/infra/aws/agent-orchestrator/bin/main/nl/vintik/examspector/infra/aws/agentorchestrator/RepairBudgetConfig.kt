package nl.vintik.examspector.infra.aws.agentorchestrator

/**
 * The one server-owned repair-attempt limit (Req 5.6, 15.5). The Runner hands the same value to the stream
 * reducer (which stops collecting past it) and to `ReportAssembler` (which admits attempts against it), so
 * the two can never disagree. It is read from `REPAIR_MAX_ATTEMPTS` only; no request field reaches it.
 * The default of 3 is chosen, not measured.
 */
internal data class RepairBudgetConfig(val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS) {
    init {
        require(maxAttempts >= 0) { "maxAttempts must be >= 0" }
    }

    companion object {
        const val MAX_ATTEMPTS_ENV = "REPAIR_MAX_ATTEMPTS"
        const val DEFAULT_MAX_ATTEMPTS = 3

        /** Absent or blank uses the default; a present value that is not a non-negative integer fails fast. */
        fun fromEnvironment(env: Map<String, String> = System.getenv()): RepairBudgetConfig {
            val raw = env[MAX_ATTEMPTS_ENV]?.takeIf { it.isNotBlank() } ?: return RepairBudgetConfig()
            return RepairBudgetConfig(requireNotNull(raw.trim().toIntOrNull()) { "$MAX_ATTEMPTS_ENV must be an integer" })
        }
    }
}
