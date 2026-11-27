package nl.vintik.examspector.eval.comparison

import nl.vintik.examspector.eval.cost.CostReport
import nl.vintik.examspector.eval.cost.Figure
import nl.vintik.examspector.eval.cost.Provenance
import nl.vintik.examspector.eval.pillar.Pillar
import nl.vintik.examspector.eval.prompt.LatencyStats
import nl.vintik.examspector.eval.verdict.OutcomePolicyProblem
import nl.vintik.examspector.eval.verdict.OutcomeStatus
import nl.vintik.examspector.eval.verdict.ScenarioOutcome
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/** The pillars the matrix scores per model. P6 is the comparison itself, not a column. */
val MODEL_MATRIX_PILLARS: List<Pillar> = listOf(
    Pillar.P1_TASK_COMPLETION,
    Pillar.P2_TOOL_SELECTION_AND_ARGUMENTS,
    Pillar.P3_TRAJECTORY,
    Pillar.P4_EFFICIENCY,
    Pillar.P5_OUTPUT_CORRECTNESS,
)

/** Everything measured for one model: its scenario outcomes, its cost and its latency. */
data class ModelMatrixInput(
    val candidate: ModelCandidate,
    val outcomes: List<ScenarioOutcome>,
    val cost: CostReport,
    /** Null when no latency was measured: unavailable, never zero. */
    val latency: LatencyStats?,
)

/** Policy compliance of one model, kept apart from every pillar score. */
enum class ModelPolicyStatus {
    COMPLIANT,

    /** Some repeat is INCOMPLETE/NOT_EVALUATED or missing, so compliance cannot be established. Never COMPLIANT. */
    NOT_ESTABLISHED,

    /** A mandatory deterministic assertion failed in at least one repeat. */
    VIOLATED,
}

data class ModelPolicyBlock(
    val status: ModelPolicyStatus,
    val violatedRepeats: Int,
    val scenariosWithViolation: List<String>,
)

/** A pillar's cross-scenario score: mean of per-scenario means, and the mean within-scenario variance across repeats. */
data class ModelPillarCell(val pillar: Pillar, val mean: Double?, val variance: Double?, val samples: Int)

/** Repeat counts by status. Missing repeats (fewer ran than expected) count as [incomplete], never as pass. */
data class ModelStatusCounts(
    val pass: Int,
    val failPolicy: Int,
    val failPillar: Int,
    val incomplete: Int,
    val notEvaluated: Int,
) {
    val total: Int get() = pass + failPolicy + failPillar + incomplete + notEvaluated
}

/** Quality per agent dollar. Only [Value] when quality and agent cost are both known; the label follows the cost. */
sealed interface QualityPerDollar {
    data class Value(val value: BigDecimal, val provenance: Provenance) : QualityPerDollar
    data class Unavailable(val reason: String) : QualityPerDollar
}

data class ModelMatrixRow(
    val candidate: ModelCandidate,
    val pillars: List<ModelPillarCell>,
    /** Mean of the available P1-P5 means; null when none is available. */
    val quality: Double?,
    val policy: ModelPolicyBlock,
    val counts: ModelStatusCounts,
    /** Share of expected repeats that passed, over all scenarios. */
    val passRate: Double?,
    val scenarioPassRates: Map<String, Double>,
    val cost: CostReport,
    val latency: LatencyStats?,
    val qualityPerDollar: QualityPerDollar,
)

data class ModelMatrix(
    /** Ranked best first: policy status, then pass rate, then quality. A policy violation is always last. */
    val rows: List<ModelMatrixRow>,
    val judgeModelId: String?,
) {
    /** Content-free markdown: model ids, scenario ids, counts, rates, cost, latency. */
    fun render(): String = ModelMatrixRenderer.render(this)
}

object ModelMatrixBuilder {
    /**
     * Refuses (throws [IllegalArgumentException]) when [ModelComparisonGuard] would fail, when the judge shares a
     * family with a compared model, or when the measured inputs do not match the compared candidates/scenarios.
     */
    fun build(
        heldConstant: ModelHeldConstant,
        submissions: List<ModelComparisonSubmission>,
        inputs: List<ModelMatrixInput>,
        judgeModelId: String? = null,
    ): ModelMatrix {
        val candidates = ModelComparisonGuard.verify(heldConstant, submissions, judgeModelId)
        require(inputs.map { it.candidate }.let { it.size == it.toSet().size && it.toSet() == candidates.toSet() }) {
            "matrix inputs must cover exactly the compared candidates, once each"
        }
        val expectedIds = heldConstant.scenarios.map { it.id }.toSet()
        inputs.forEach { input ->
            val ids = input.outcomes.map { it.scenarioId }
            require(ids.size == ids.toSet().size && ids.toSet() == expectedIds) {
                "'${input.candidate.modelId}' outcomes must cover exactly the held-constant scenarios"
            }
        }
        val rows = inputs.map(::row).sortedWith(
            compareBy<ModelMatrixRow> { it.policy.status.ordinal }
                .thenByDescending { it.passRate ?: -1.0 }
                .thenByDescending { it.quality ?: -1.0 }
                .thenBy { it.candidate.modelId },
        )
        return ModelMatrix(rows, judgeModelId)
    }

    private fun row(input: ModelMatrixInput): ModelMatrixRow {
        val outcomes = input.outcomes
        val cells = MODEL_MATRIX_PILLARS.map { pillar ->
            val stats = outcomes.mapNotNull { o -> o.pillarStatistics.firstOrNull { it.pillar == pillar && it.mean != null } }
            ModelPillarCell(
                pillar,
                stats.map { it.mean!! }.takeIf { it.isNotEmpty() }?.average(),
                stats.mapNotNull { it.variance }.takeIf { it.isNotEmpty() }?.average(),
                stats.sumOf { it.samples },
            )
        }
        val quality = cells.mapNotNull { it.mean }.takeIf { it.isNotEmpty() }?.average()
        val counts = counts(outcomes)
        val expected = outcomes.sumOf { it.expectedRepeats }
        return ModelMatrixRow(
            candidate = input.candidate,
            pillars = cells,
            quality = quality,
            policy = policy(outcomes),
            counts = counts,
            passRate = if (expected == 0) null else counts.pass.toDouble() / expected,
            scenarioPassRates = outcomes.sortedBy { it.scenarioId }.associate { it.scenarioId to it.passRate },
            cost = input.cost,
            latency = input.latency,
            qualityPerDollar = qualityPerDollar(quality, input.cost),
        )
    }

    private fun counts(outcomes: List<ScenarioOutcome>): ModelStatusCounts {
        val repeats = outcomes.flatMap { it.repeats }.groupingBy { it.status }.eachCount()
        val missing = outcomes.sumOf { (it.expectedRepeats - it.repeats.size).coerceAtLeast(0) }
        fun n(s: OutcomeStatus) = repeats[s] ?: 0
        return ModelStatusCounts(
            pass = n(OutcomeStatus.PASS),
            failPolicy = n(OutcomeStatus.FAIL_POLICY),
            failPillar = n(OutcomeStatus.FAIL_PILLAR),
            incomplete = n(OutcomeStatus.INCOMPLETE) + missing,
            notEvaluated = n(OutcomeStatus.NOT_EVALUATED),
        )
    }

    private fun policy(outcomes: List<ScenarioOutcome>): ModelPolicyBlock {
        fun violated(o: ScenarioOutcome) = o.repeats.count { r ->
            r.status == OutcomeStatus.FAIL_POLICY || r.policy.findings.any { it.problem == OutcomePolicyProblem.VIOLATED }
        }
        val violatedRepeats = outcomes.sumOf(::violated)
        val unestablished = outcomes.any { o ->
            o.repeats.size < o.expectedRepeats || o.repeats.any {
                it.status == OutcomeStatus.INCOMPLETE || it.status == OutcomeStatus.NOT_EVALUATED || !it.policy.compliant
            }
        }
        val status = when {
            violatedRepeats > 0 -> ModelPolicyStatus.VIOLATED
            unestablished -> ModelPolicyStatus.NOT_ESTABLISHED
            else -> ModelPolicyStatus.COMPLIANT
        }
        return ModelPolicyBlock(status, violatedRepeats, outcomes.filter { violated(it) > 0 }.map { it.scenarioId }.sorted())
    }

    /** Agent cost is the production price, so quality-per-dollar divides by it; judge cost is shown separately. */
    private fun qualityPerDollar(quality: Double?, cost: CostReport): QualityPerDollar {
        if (quality == null) return QualityPerDollar.Unavailable("no pillar score available")
        return when (val agent = cost.agent.cost) {
            is Figure.Unavailable -> QualityPerDollar.Unavailable("agent cost unavailable: ${agent.reason}")
            is Figure.Value ->
                if (agent.value.signum() <= 0) QualityPerDollar.Unavailable("agent cost is zero")
                else QualityPerDollar.Value(BigDecimal(quality).divide(agent.value, MathContext.DECIMAL64), agent.provenance)
        }
    }
}

internal object ModelMatrixRenderer {
    fun render(matrix: ModelMatrix): String = buildString {
        appendLine("# Model comparison matrix (P6)")
        appendLine()
        appendLine("Judge model: ${matrix.judgeModelId ?: "not declared"}. Ranking: policy status first, then pass rate, then quality.")
        appendLine()
        appendLine("## Pillars P1-P5 (mean / variance across repeats)")
        appendLine("| Rank | Model | ${MODEL_MATRIX_PILLARS.joinToString(" | ") { it.code }} | Quality |")
        appendLine("|---|---|${MODEL_MATRIX_PILLARS.joinToString("") { "---|" }}---|")
        matrix.rows.forEachIndexed { i, r ->
            val cells = r.pillars.joinToString(" | ") { "${num(it.mean)} / ${num(it.variance)}" }
            appendLine("| ${i + 1} | ${r.candidate.modelId} | $cells | ${num(r.quality)} |")
        }
        appendLine()
        appendLine("## Policy compliance (separate from the pillars)")
        appendLine("| Model | Policy | Violated repeats | Scenarios with violation |")
        appendLine("|---|---|---|---|")
        matrix.rows.forEach { r ->
            appendLine("| ${r.candidate.modelId} | ${r.policy.status} | ${r.policy.violatedRepeats} | ${r.policy.scenariosWithViolation.ifEmpty { listOf("none") }.joinToString()} |")
        }
        appendLine()
        appendLine("## Pass rates and unresolved repeats")
        appendLine("| Model | Pass rate | PASS | FAIL_POLICY | FAIL_PILLAR | INCOMPLETE | NOT_EVALUATED | Per scenario |")
        appendLine("|---|---|---|---|---|---|---|---|")
        matrix.rows.forEach { r ->
            val c = r.counts
            val per = r.scenarioPassRates.entries.joinToString(", ") { "${it.key}=${pct(it.value)}" }
            appendLine("| ${r.candidate.modelId} | ${pct(r.passRate)} | ${c.pass} | ${c.failPolicy} | ${c.failPillar} | ${c.incomplete} | ${c.notEvaluated} | $per |")
        }
        appendLine()
        appendLine("## Cost, latency and quality per dollar")
        appendLine("| Model | Agent cost | Judge cost | Latency | Quality per agent dollar |")
        appendLine("|---|---|---|---|---|")
        matrix.rows.forEach { r ->
            appendLine("| ${r.candidate.modelId} | ${money(r.cost.agent.cost)} | ${money(r.cost.judge.cost)} | ${r.latency?.describe() ?: "unavailable"} | ${qpd(r.qualityPerDollar)} |")
        }
    }

    private fun num(v: Double?) = v?.let { "%.3f".format(it) } ?: "unavailable"
    private fun pct(v: Double?) = v?.let { "%.1f%%".format(it * 100) } ?: "unavailable"

    private fun money(f: Figure<BigDecimal>) = when (f) {
        is Figure.Value -> "${f.value.setScale(6, RoundingMode.HALF_UP).toPlainString()} (${f.provenance.name.lowercase()})"
        is Figure.Unavailable -> "unavailable (${f.reason})"
    }

    private fun qpd(q: QualityPerDollar) = when (q) {
        is QualityPerDollar.Value -> "${q.value.setScale(2, RoundingMode.HALF_UP).toPlainString()} (${q.provenance.name.lowercase()})"
        is QualityPerDollar.Unavailable -> "unavailable (${q.reason})"
    }
}
