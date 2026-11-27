package nl.vintik.examspector.eval.prompt

import kotlinx.serialization.json.Json
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.cost.CostReport
import nl.vintik.examspector.eval.cost.CostRole
import nl.vintik.examspector.eval.cost.Figure
import nl.vintik.examspector.eval.cost.Phase
import nl.vintik.examspector.eval.cost.UsageRecord
import nl.vintik.examspector.eval.selection.RepeatCount

/** Loads the versioned revalidation fixtures from the classpath. Invalid fixtures fail loudly. */
object RevalidationFixtureLoader {
    const val RESOURCE = "/prompt-evals/revalidation-cases.json"
    const val SUPPORTED_SCHEMA_VERSION = 1

    private val json = Json { ignoreUnknownKeys = false }

    fun load(resource: String = RESOURCE): List<RevalidationCase> {
        val text = checkNotNull(RevalidationFixtureLoader::class.java.getResource(resource)) { "fixture resource missing: $resource" }
            .readText()
        return parse(text)
    }

    fun parse(text: String): List<RevalidationCase> {
        val set = json.decodeFromString(RevalidationFixtureSet.serializer(), text)
        check(set.schemaVersion == SUPPORTED_SCHEMA_VERSION) { "unsupported fixture schemaVersion ${set.schemaVersion}" }
        val duplicates = set.cases.groupBy { it.id }.filterValues { it.size > 1 }.keys
        check(duplicates.isEmpty()) { "duplicate case ids: $duplicates" }
        check(set.cases.isNotEmpty()) { "no cases" }
        return set.cases
    }
}

/** One repeat of one case. [error] is set when the port threw: that is a failure, never a pass. */
data class RevalidationCaseRun(
    val caseId: String,
    val expectation: RevalidationExpectation,
    val repeat: Int,
    val assertions: List<AssertionOutcome>,
    val latencyMillis: Long?,
    val error: String?,
) {
    val passed: Boolean get() = error == null && assertions.isNotEmpty() && assertions.all { it.passed }
}

/**
 * Aggregated result. Rates are `null` when their denominator is zero: unavailable, not 0%.
 *
 *  - [falseAcceptRate]: share of repeats of REJECT_* cases that were NOT rejected as expected.
 *  - [falseRejectRate]: share of repeats of ACCEPT cases that were not accepted.
 *  - [inconsistentCases]: cases whose repeats disagreed (some passed, some failed): a P5 consistency signal.
 */
data class RevalidationEvalReport(
    val modelLabel: String,
    val repeats: Int,
    val runs: List<RevalidationCaseRun>,
    val cost: CostReport,
    val latency: LatencyStats?,
) {
    val passRate: Double? get() = rate(runs) { it.passed }
    val falseAcceptRate: Double? get() = rate(runs.filter { it.expectation != RevalidationExpectation.ACCEPT }) { !it.passed }
    val falseRejectRate: Double? get() = rate(runs.filter { it.expectation == RevalidationExpectation.ACCEPT }) { !it.passed }
    val inconsistentCases: List<String>
        get() = runs.groupBy { it.caseId }.filterValues { g -> g.any { it.passed } && g.any { !it.passed } }.keys.sorted()

    /** Content-free: ids, assertion names, counts, rates, latency, cost. Never question text. */
    fun render(): String = buildString {
        appendLine("# Revalidation prompt eval")
        appendLine()
        appendLine("Model: $modelLabel | repeats per case: $repeats | runs: ${runs.size}")
        appendLine()
        appendLine("Coverage: ${RevalidationEvalCoverage.STATEMENT}")
        appendLine()
        appendLine("| Metric | Value |")
        appendLine("|---|---|")
        appendLine("| Pass rate | ${pct(passRate)} |")
        appendLine("| False-accept rate (bad proposal let through) | ${pct(falseAcceptRate)} |")
        appendLine("| False-reject rate (sound proposal blocked) | ${pct(falseRejectRate)} |")
        appendLine("| Cases with inconsistent repeats | ${inconsistentCases.ifEmpty { listOf("none") }.joinToString()} |")
        appendLine("| Latency per call | ${latency?.describe() ?: "unavailable"} |")
        appendLine("| Agent cost (revalidation) | ${money(cost.agent.cost)} |")
        appendLine("| Judge cost | ${money(cost.judge.cost)} (no judge is used in this eval) |")
        appendLine("| Total cost | ${money(cost.total.cost)} |")
        appendLine()
        appendLine("Failures:")
        val failed = runs.filterNot { it.passed }
        if (failed.isEmpty()) appendLine("- none")
        failed.forEach { r ->
            val why = r.error?.let { "error: $it" } ?: r.assertions.filterNot { it.passed }.joinToString { "${it.name} (${it.detail})" }
            appendLine("- ${r.caseId} repeat ${r.repeat}: $why")
        }
    }

    private fun rate(group: List<RevalidationCaseRun>, predicate: (RevalidationCaseRun) -> Boolean): Double? =
        PromptEvalSupport.rate(group, predicate)

    private fun pct(value: Double?) = PromptEvalSupport.pct(value)

    private fun money(figure: Figure<java.math.BigDecimal>) = PromptEvalSupport.money(figure)
}

/** The honest coverage statement, printed in every report. */
object RevalidationEvalCoverage {
    const val STATEMENT: String =
        "This eval covers only the revalidation path the application owns: the deterministic structure " +
            "check and the inherited per-dimension review prompts applied to a proposed question. It does " +
            "NOT cover the harness's internal prompts, the agent's decision to revalidate, how it writes " +
            "proposals, or tool selection (indirect only, observed in full-flow evals). Expected outcomes " +
            "are human labels on a small fixture set, not ground truth. No judge model is used."
}

/** Runs the plan against a [RevalidationModelPort]. Pure orchestration: no AWS, no model of its own. */
class RevalidationEvalRunner(
    private val port: RevalidationModelPort,
    private val ledger: CostLedger,
    private val modelLabel: String,
) {
    suspend fun run(cases: List<RevalidationCase>, repeats: RepeatCount): RevalidationEvalReport {
        val runs = mutableListOf<RevalidationCaseRun>()
        val latencies = mutableListOf<Long>()
        for (case in cases) {
            for (repeat in 1..repeats.value) {
                val outcome = runCatching { port.revalidate(case.proposal, case.examContext) }
                val run = outcome.getOrNull()
                if (run != null) {
                    ledger.record(UsageRecord(CostRole.AGENT, PHASE, run.usage))
                    latencies += run.latencyMillis
                } else {
                    // A failed call is still a call that may have cost money; record it as unreported usage.
                    ledger.record(UsageRecord(CostRole.AGENT, PHASE, null))
                }
                runs += RevalidationCaseRun(
                    caseId = case.id,
                    expectation = case.expectation,
                    repeat = repeat,
                    assertions = run?.let { RevalidationAssertions.evaluate(case, it.result) }.orEmpty(),
                    latencyMillis = run?.latencyMillis,
                    // Class name only: an exception message could echo question content.
                    error = outcome.exceptionOrNull()?.let { it::class.simpleName ?: "Exception" },
                )
            }
        }
        val stats = LatencyStats.of(latencies)
        return RevalidationEvalReport(modelLabel, repeats.value, runs, ledger.report(), stats)
    }

    companion object {
        val PHASE = Phase("revalidation")
    }
}
