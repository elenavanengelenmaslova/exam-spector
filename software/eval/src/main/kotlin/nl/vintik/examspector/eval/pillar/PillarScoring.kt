package nl.vintik.examspector.eval.pillar

/** A normalised evaluator result: [value] is in 0.0..1.0. */
data class PillarEvaluatorResult(val evaluatorId: String, val value: Double) {
    init {
        require(value in 0.0..1.0) { "Evaluator value must be within 0.0..1.0" }
    }
}

/** Policy compliance outcome, reported beside (never inside) the pillar scores. */
enum class PillarPolicyOutcome { PASSED, FAILED, NOT_EVALUATED }

data class PillarScoreReport(
    /** Mean of the scored evaluators per pillar; null when no evaluator of that pillar produced a result. */
    val pillarScores: Map<Pillar, Double?>,
    val policyCompliance: PillarPolicyOutcome,
    /** Ids not present in the catalog; reported, never silently dropped or scored. */
    val unmapped: List<String>,
)

/** Pure aggregation. Policy-compliance results never enter a pillar score. */
object PillarScoring {
    fun score(results: List<PillarEvaluatorResult>): PillarScoreReport {
        val entries = results.map { it to PillarEvaluatorCatalog.find(it.evaluatorId) }
        val perPillar = Pillar.entries.associateWith { pillar ->
            entries
                .filter { (_, entry) -> entry != null && pillar in entry.pillars }
                .map { (result, _) -> result.value }
                .takeIf { it.isNotEmpty() }
                ?.average()
        }
        val policy = entries.filter { (_, entry) -> entry?.isPolicyCompliance == true }.map { it.first.value }
        val outcome = when {
            policy.isEmpty() -> PillarPolicyOutcome.NOT_EVALUATED
            policy.all { it == 1.0 } -> PillarPolicyOutcome.PASSED
            else -> PillarPolicyOutcome.FAILED
        }
        return PillarScoreReport(perPillar, outcome, entries.filter { it.second == null }.map { it.first.evaluatorId })
    }
}
