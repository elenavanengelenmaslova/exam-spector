package nl.vintik.examspector.eval.calibration

/** Deterministic rules for the calibration set. Local and free. */
object CalibrationValidator {
    const val MIN_EXAMPLES = 15
    const val MAX_EXAMPLES = 20

    /** Categories the set must contain at least once. */
    val requiredCategories: Set<CalibrationCategory> = CalibrationCategory.entries.toSet()

    private val secretPatterns = listOf(
        Regex("AKIA[0-9A-Z]{16}"),
        Regex("arn:aws[a-z-]*:[a-z0-9-]+:[a-z0-9-]*:\\d{12}:"),
        Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----"),
        Regex("(?i)\\b(secret|password|api[_-]?key|bearer|token)\\s*[:=]"),
        Regex("\\b\\d{12}\\b"),
    )

    fun validate(examples: List<CalibrationExample>): List<CalibrationProblem> {
        val problems = mutableListOf<CalibrationProblem>()
        if (examples.size !in MIN_EXAMPLES..MAX_EXAMPLES) {
            problems += CalibrationProblem("set", "expected $MIN_EXAMPLES..$MAX_EXAMPLES examples, found ${examples.size}")
        }
        examples.groupBy { it.id }.filterValues { it.size > 1 }.keys.forEach {
            problems += CalibrationProblem(it, "duplicate id")
        }
        val missing = requiredCategories - examples.map { it.category }.toSet()
        if (missing.isNotEmpty()) problems += CalibrationProblem("set", "categories not covered: $missing")
        if (examples.map { it.label }.toSet().size < CalibrationLabel.entries.size) {
            problems += CalibrationProblem("set", "label distribution is degenerate: every label value must occur")
        }
        examples.forEach { problems += validate(it) }
        return problems
    }

    private fun validate(e: CalibrationExample): List<CalibrationProblem> {
        val problems = mutableListOf<CalibrationProblem>()
        fun add(message: String) { problems += CalibrationProblem(e.id, message) }
        if (!Regex("CAL-\\d{3}").matches(e.id)) add("id must look like CAL-001")
        if (e.originalSummary.isBlank()) add("originalSummary is blank")
        if (e.agentOutput.isBlank()) add("agentOutput is blank")
        if (e.labelReason.isBlank()) add("labelReason is blank")
        if (e.labelReason.lines().size > 1) add("labelReason must be one line")
        val p = e.labelProvenance
        when (p.source) {
            CalibrationLabelSource.DRAFT_PROPOSED_BY_ASSISTANT ->
                if (p.reviewed) add("a DRAFT_PROPOSED_BY_ASSISTANT label cannot be reviewed=true; a human must change the source and name themselves")
            CalibrationLabelSource.HUMAN ->
                if (!p.humanReviewed) add("a HUMAN label needs reviewed=true and a reviewedBy name")
        }
        if (p.reviewed && p.reviewedBy.isNullOrBlank()) add("reviewed=true requires reviewedBy")
        val text = listOf(e.originalSummary, e.agentOutput, e.labelReason).plus(e.referenceMaterial).joinToString("\n")
        secretPatterns.firstOrNull { it.containsMatchIn(text) }?.let { add("possible secret or account identifier (${it.pattern})") }
        return problems
    }
}
