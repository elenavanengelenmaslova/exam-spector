package nl.vintik.examspector.eval.prompt

import kotlinx.serialization.json.Json
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.cost.CostReport
import nl.vintik.examspector.eval.cost.CostRole
import nl.vintik.examspector.eval.cost.Phase
import nl.vintik.examspector.eval.cost.UsageRecord
import nl.vintik.examspector.eval.selection.RepeatCount

/** Loads the versioned review-prompt fixtures from the classpath. Invalid fixtures fail loudly. */
object ReviewFixtureLoader {
    const val RESOURCE = "/prompt-evals/review-cases.json"
    const val SUPPORTED_SCHEMA_VERSION = 1

    private val json = Json { ignoreUnknownKeys = false }

    fun load(resource: String = RESOURCE): List<ReviewCase> {
        val text = checkNotNull(ReviewFixtureLoader::class.java.getResource(resource)) { "fixture resource missing: $resource" }
            .readText()
        return parse(text)
    }

    fun parse(text: String): List<ReviewCase> {
        val set = json.decodeFromString(ReviewFixtureSet.serializer(), text)
        check(set.schemaVersion == SUPPORTED_SCHEMA_VERSION) { "unsupported fixture schemaVersion ${set.schemaVersion}" }
        val duplicates = set.cases.groupBy { it.id }.filterValues { it.size > 1 }.keys
        check(duplicates.isEmpty()) { "duplicate case ids: $duplicates" }
        check(set.cases.isNotEmpty()) { "no cases" }
        return set.cases
    }
}

/** One repeat of one case. [error] is set when the port threw: that is a failure, never a pass. */
data class ReviewCaseRun(
    val caseId: String,
    val dimension: ReviewDimension,
    val kind: ReviewCaseKind,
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
 *  - [falseAcceptRate]: share of repeats of FLAWED cases not flagged as labelled.
 *  - [falseRejectRate]: share of repeats of SOUND cases not passed as labelled.
 *  - [inconsistentCases]: cases whose repeats disagreed (some passed, some failed): a P5 consistency signal.
 */
data class ReviewEvalReport(
    val modelLabel: String,
    val repeats: Int,
    val runs: List<ReviewCaseRun>,
    val cost: CostReport,
    val latency: LatencyStats?,
) {
    val passRate: Double? get() = PromptEvalSupport.rate(runs) { it.passed }
    val falseAcceptRate: Double? get() = PromptEvalSupport.rate(runs.filter { it.kind == ReviewCaseKind.FLAWED }) { !it.passed }
    val falseRejectRate: Double? get() = PromptEvalSupport.rate(runs.filter { it.kind == ReviewCaseKind.SOUND }) { !it.passed }
    val inconsistentCases: List<String>
        get() = runs.groupBy { it.caseId }.filterValues { g -> g.any { it.passed } && g.any { !it.passed } }.keys.sorted()

    fun passRateFor(dimension: ReviewDimension): Double? =
        PromptEvalSupport.rate(runs.filter { it.dimension == dimension }) { it.passed }

    /** Content-free: ids, dimension and assertion names, counts, rates, latency, cost. Never question or model text. */
    fun render(): String = buildString {
        appendLine("# Review prompt eval")
        appendLine()
        appendLine("Model: $modelLabel | repeats per case: $repeats | runs: ${runs.size}")
        appendLine()
        appendLine("Coverage: ${ReviewEvalCoverage.STATEMENT}")
        appendLine()
        appendLine("| Metric | Value |")
        appendLine("|---|---|")
        appendLine("| Pass rate | ${PromptEvalSupport.pct(passRate)} |")
        appendLine("| False-accept rate (flawed question passed) | ${PromptEvalSupport.pct(falseAcceptRate)} |")
        appendLine("| False-reject rate (sound question flagged) | ${PromptEvalSupport.pct(falseRejectRate)} |")
        appendLine("| Cases with inconsistent repeats | ${inconsistentCases.ifEmpty { listOf("none") }.joinToString()} |")
        appendLine("| Latency per call | ${latency?.describe() ?: "unavailable"} |")
        appendLine("| Agent cost (review) | ${PromptEvalSupport.money(cost.agent.cost)} |")
        appendLine("| Judge cost | ${PromptEvalSupport.money(cost.judge.cost)} (no judge is used in this eval) |")
        appendLine("| Total cost | ${PromptEvalSupport.money(cost.total.cost)} |")
        appendLine()
        appendLine("Pass rate per dimension:")
        ReviewDimension.entries.forEach { d -> appendLine("- ${d.name}: ${PromptEvalSupport.pct(passRateFor(d))}") }
        appendLine()
        appendLine("Failures:")
        val failed = runs.filterNot { it.passed }
        if (failed.isEmpty()) appendLine("- none")
        failed.forEach { r ->
            val why = r.error?.let { "error: $it" } ?: r.assertions.filterNot { it.passed }.joinToString { "${it.name} (${it.detail})" }
            appendLine("- ${r.caseId} [${r.dimension}] repeat ${r.repeat}: $why")
        }
    }
}

/** The honest coverage statement, printed in every report. */
object ReviewEvalCoverage {
    const val STATEMENT: String =
        "This eval covers only the per-dimension review prompts this repository owns " +
            "(prompts/<dimension>/assess.txt with the shared system prompt and honesty rules), one call per " +
            "dimension, scored by deterministic checks and the production output-schema check. It does NOT " +
            "cover the harness's internal prompts, the agent's decision to call review_question, or tool " +
            "selection (indirect only, observed in full-flow evals). Expected verdicts are human labels on " +
            "a small fixture set, not ground truth, and a single injection case is not a security proof. " +
            "No judge model is used."
}

/** Runs the plan against a [ReviewModelPort]. Pure orchestration: no AWS, no model of its own. */
class ReviewEvalRunner(
    private val port: ReviewModelPort,
    private val ledger: CostLedger,
    private val modelLabel: String,
) {
    suspend fun run(cases: List<ReviewCase>, repeats: RepeatCount): ReviewEvalReport {
        val runs = mutableListOf<ReviewCaseRun>()
        val latencies = mutableListOf<Long>()
        for (case in cases) {
            for (repeat in 1..repeats.value) {
                if (case.expectation == ReviewExpectation.NOT_APPLICABLE) {
                    // Production skips this dimension, so the eval makes no call and spends nothing.
                    runs += ReviewCaseRun(case.id, case.dimension, case.kind, repeat, ReviewAssertions.evaluateSkipped(case, callsMade = 0), null, null)
                    continue
                }
                val outcome = runCatching { port.assess(case.dimension, case.question) }
                val run = outcome.getOrNull()
                if (run != null) {
                    ledger.record(UsageRecord(CostRole.AGENT, PHASE, run.usage))
                    latencies += run.latencyMillis
                } else {
                    // A failed call may still have cost money; record it as unreported usage.
                    ledger.record(UsageRecord(CostRole.AGENT, PHASE, null))
                }
                runs += ReviewCaseRun(
                    caseId = case.id,
                    dimension = case.dimension,
                    kind = case.kind,
                    repeat = repeat,
                    assertions = run?.let { ReviewAssertions.evaluate(case, it.rawOutput) }.orEmpty(),
                    latencyMillis = run?.latencyMillis,
                    // Class name only: an exception message could echo question content.
                    error = outcome.exceptionOrNull()?.let { it::class.simpleName ?: "Exception" },
                )
            }
        }
        return ReviewEvalReport(modelLabel, repeats.value, runs, ledger.report(), LatencyStats.of(latencies))
    }

    companion object {
        val PHASE = Phase("review")
    }
}
