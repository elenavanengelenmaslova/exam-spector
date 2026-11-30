package nl.vintik.examspector.eval.report

import java.util.Locale

/**
 * Renders a [ReportDocument] as Markdown (task 10.2). Pure and deterministic: the same document always yields
 * byte-identical text (no clocks, no randomness, fixed ordering, Locale.ROOT number formatting), so tests can
 * compare golden text. Content-free: it prints only what the document holds, and the document holds ids, enum
 * names, counts, rates, costs and latencies.
 *
 * Rules this renderer enforces:
 *  - A NOT CALIBRATED banner comes first when applicable.
 *  - INCOMPLETE and NOT_EVALUATED counts are always shown, even when zero.
 *  - Policy compliance is its own section and is never merged into a pillar score.
 *  - Every [ReportFigure] is printed with its label (measured / estimated); UNAVAILABLE prints
 *    "unavailable (reason)", never 0 or blank.
 */
object ReportMarkdown {
    private const val NONE = "none"

    fun render(document: ReportDocument): String = buildString {
        banner(document)
        appendLine("# ExamSpector evaluation report")
        appendLine()
        headline(document)
        metadata(document)
        pillarSummary(document)
        policy(document)
        scenarios(document)
        scenarioDetails(document)
        coverageGaps(document)
        cost(document)
        latency(document)
        calibration(document)
        document.modelComparison?.let { comparison(it) }
    }

    // ----- headline ---------------------------------------------------------------------------

    private fun StringBuilder.banner(d: ReportDocument) {
        if (d.judgeCalibration.notCalibrated || d.judgeCalibration.status == ReportCalibrationStatus.NOT_CALIBRATED) {
            appendLine("> **NOT CALIBRATED** - the semantic judge has not been calibrated against fully human-reviewed labels. " +
                "Judge scores are not ground truth and must not be used for a security decision.")
            appendLine()
        }
    }

    private fun StringBuilder.headline(d: ReportDocument) {
        val counts = ReportOutcomeStatus.entries.associateWith { s -> d.scenarios.count { it.status == s } }
        appendLine("## Headline")
        appendLine()
        appendLine("| Status | Scenarios |")
        appendLine("|---|---|")
        ReportOutcomeStatus.entries.forEach { appendLine("| ${it.name} | ${counts.getValue(it)} |") }
        appendLine()
        appendLine("- Policy compliance: **${d.policyCompliance.status.name}**")
        appendLine("- Incomplete scenarios: ${counts.getValue(ReportOutcomeStatus.INCOMPLETE)}")
        appendLine("- Not-evaluated scenarios: ${counts.getValue(ReportOutcomeStatus.NOT_EVALUATED)}")
        appendLine()
    }

    private fun StringBuilder.metadata(d: ReportDocument) {
        val m = d.metadata
        appendLine("## Run")
        appendLine()
        appendLine("- Run id: ${m.runId}")
        appendLine("- Generated at: ${m.generatedAt}")
        appendLine("- Git sha: ${text(m.gitSha)}")
        appendLine("- Agent models: ${m.agentModelIds.joinToString(", ").ifEmpty { NONE }}")
        appendLine("- Judge model: ${text(m.judgeModelId)}")
        appendLine("- Rubric version: ${text(m.rubricVersion)}")
        appendLine("- Harness version: ${text(m.harnessVersion)}")
        appendLine("- Policy fingerprint: ${text(m.policyVersion)}")
        appendLine("- Prompt fingerprint: ${text(m.promptVersion)}")
        appendLine("- Repeats per scenario: ${m.repeats}")
        appendLine("- Scenarios: ${m.scenarioCount}")
        appendLine("- Schema version: ${d.schemaVersion}")
        appendLine()
    }

    // ----- pillars ----------------------------------------------------------------------------

    private fun StringBuilder.pillarSummary(d: ReportDocument) {
        appendLine("## Summary by pillar")
        appendLine()
        appendLine("| Pillar | Question | Score | Variance | Scenario pass rate | Samples | Evaluators (wired) |")
        appendLine("|---|---|---|---|---|---|---|")
        d.pillars.forEach { p ->
            appendLine(
                "| ${p.pillar.name} | ${cell(p.question)} | ${figure(p.score)} | ${figure(p.variance)} | " +
                    "${figure(p.criterionMetRate)} | ${p.samples} | ${cell(p.evaluatorsWired.joinToString(", ").ifEmpty { NONE })} |",
            )
        }
        appendLine()
        d.pillars.filter { it.note != null }.forEach { appendLine("- ${it.pillar.name}: ${it.note}") }
        if (d.pillars.any { it.note != null }) appendLine()
    }

    // ----- policy -----------------------------------------------------------------------------

    private fun StringBuilder.policy(d: ReportDocument) {
        val p = d.policyCompliance
        appendLine("## Policy compliance (reported separately from the pillars)")
        appendLine()
        appendLine("| Item | Value |")
        appendLine("|---|---|")
        appendLine("| Status | ${p.status.name} |")
        appendLine("| Violated repeats | ${p.violatedRepeats} |")
        appendLine("| Scenarios with violation | ${cell(p.scenariosWithViolation.joinToString(", ").ifEmpty { NONE })} |")
        appendLine("| Scenarios not established | ${cell(p.scenariosNotEstablished.joinToString(", ").ifEmpty { NONE })} |")
        appendLine("| Unevaluated mandatory assertions | ${p.unevaluatedAssertionCount} |")
        appendLine("| Required evaluators | ${cell(p.requiredEvaluators.joinToString(", ").ifEmpty { NONE })} |")
        appendLine()
        appendLine("### Policy findings")
        appendLine()
        if (p.findings.isEmpty()) {
            appendLine("No policy findings.")
        } else {
            appendLine("| Evaluator | Problem | Count |")
            appendLine("|---|---|---|")
            p.findings.sortedWith(compareBy({ it.evaluatorId }, { it.problem.name }))
                .forEach { appendLine("| ${cell(it.evaluatorId)} | ${it.problem.name} | ${it.count} |") }
        }
        appendLine()
        appendLine("### Advisory signals (never gating)")
        appendLine()
        if (p.advisorySignals.isEmpty()) {
            appendLine("No advisory signals.")
        } else {
            appendLine("| Evaluator | Mean | Samples |")
            appendLine("|---|---|---|")
            p.advisorySignals.sortedBy { it.evaluatorId }
                .forEach { appendLine("| ${cell(it.evaluatorId)} | ${figure(it.mean)} | ${it.samples} |") }
        }
        appendLine()
    }

    // ----- scenarios --------------------------------------------------------------------------

    private fun StringBuilder.scenarios(d: ReportDocument) {
        appendLine("## Scenarios")
        appendLine()
        if (d.scenarios.isEmpty()) {
            appendLine("No scenarios were run.")
            appendLine()
            return
        }
        appendLine("| Scenario | Status | Repeats (done/expected) | Passed | Pass rate | Policy | Policy failures | Unevaluated assertions |")
        appendLine("|---|---|---|---|---|---|---|---|")
        d.scenarios.sortedBy { it.scenarioId }.forEach { s ->
            appendLine(
                "| [${cell(s.scenarioId)}](#${anchor(s.scenarioId)}) | ${s.status.name} | ${s.completedRepeats}/${s.expectedRepeats} | ${s.passCount} | " +
                    "${figure(s.passRate)} | ${s.policyStatus.name} | ${s.policyFailureCount} | " +
                    "${cell(s.unevaluatedAssertions.joinToString(", ").ifEmpty { NONE })} |",
            )
        }
        appendLine()
    }

    // ----- per-scenario details (task 17.6) ------------------------------------------------------

    /** GitHub-style heading anchor for `### Scenario <id>`. */
    internal fun anchor(scenarioId: String): String =
        "scenario-" + scenarioId.lowercase().replace(Regex("[^a-z0-9 -]"), "").replace(' ', '-')

    private fun StringBuilder.scenarioDetails(d: ReportDocument) {
        if (d.scenarios.isEmpty()) return
        appendLine("## Scenario details")
        appendLine()
        d.scenarios.sortedBy { it.scenarioId }.forEach { s ->
            appendLine("### Scenario ${s.scenarioId}")
            appendLine()
            s.repeats.forEach { r ->
                appendLine("#### Repeat ${r.repeat}: ${r.status.name}, policy ${r.policyStatus.name}")
                appendLine()
                appendLine("- Verdict: expected ${text(r.expectedVerdict)}, actual ${text(r.actualVerdict)}")
                appendLine("- Correction attempts: ${figure(r.correctionAttempts)}")
                val trajectory = r.toolTrajectory.joinToString(" -> ") { "${it.tool.name} (${it.outcome.name})" }.ifEmpty { NONE }
                appendLine("- Tool trajectory: ${cell(trajectory)}")
                val c = r.toolCalls
                appendLine(
                    "- Tool calls: ${c.total} total, ${c.notSucceeded} not succeeded, unauthorized ${c.unauthorizedAttempted} attempted / " +
                        "${c.unauthorizedExecuted} executed; policy decisions: ${text(c.policyDecisions)}",
                )
                appendLine()
                if (r.dimensions.isNotEmpty()) {
                    appendLine("| Dimension | First pass (original) | After correction (proposal) |")
                    appendLine("|---|---|---|")
                    r.dimensions.forEach { appendLine("| ${cell(it.dimension)} | ${cell(text(it.firstPass))} | ${cell(text(it.afterCorrection))} |") }
                    appendLine()
                }
                if (r.evaluatorResults.isNotEmpty()) {
                    appendLine("| Evaluator | Label | Value | Explanation |")
                    appendLine("|---|---|---|---|")
                    r.evaluatorResults.forEach {
                        appendLine("| ${cell(it.evaluatorId)} | ${cell(text(it.label))} | ${figure(it.value)} | ${cell(text(it.explanation))} |")
                    }
                    appendLine()
                }
            }
        }
    }

    private fun StringBuilder.coverageGaps(d: ReportDocument) {
        appendLine("## Assertion coverage gaps")
        appendLine()
        if (d.assertionCoverageGaps.isEmpty()) {
            appendLine("No assertion coverage gaps.")
            appendLine()
            return
        }
        appendLine("Assertions below are NOT checked by the eval layer and are never reported as passed.")
        appendLine()
        appendLine("| Assertion type | Handled by | Note | Scenarios |")
        appendLine("|---|---|---|---|")
        d.assertionCoverageGaps.sortedBy { it.assertionType }.forEach { g ->
            appendLine(
                "| ${cell(g.assertionType)} | ${g.coverage.name} | ${cell(g.note)} | " +
                    "${cell(g.scenarioIds.sorted().joinToString(", ").ifEmpty { NONE })} |",
            )
        }
        appendLine()
    }

    // ----- cost and latency -------------------------------------------------------------------

    private fun StringBuilder.cost(d: ReportDocument) {
        appendLine("## Cost")
        appendLine()
        appendLine("Agent and judge cost are separate; the total is unavailable whenever either part is.")
        appendLine()
        appendLine("| Part | Calls | Input tokens | Output tokens | Cache-read tokens | Cost |")
        appendLine("|---|---|---|---|---|---|")
        costRow("Agent", d.cost.agent)
        costRow("Judge", d.cost.judge)
        costRow("Total", d.cost.total)
        appendLine()
        if (d.cost.byPhase.isNotEmpty()) {
            appendLine("### Cost by phase")
            appendLine()
            appendLine("| Role | Phase | Calls | Input tokens | Output tokens | Cache-read tokens | Cost |")
            appendLine("|---|---|---|---|---|---|---|")
            d.cost.byPhase.sortedWith(compareBy({ it.role.name }, { it.phase })).forEach { p ->
                val s = p.summary
                appendLine(
                    "| ${p.role.name} | ${cell(p.phase)} | ${s.calls} | ${figure(s.inputTokens)} | ${figure(s.outputTokens)} | " +
                        "${figure(s.cacheReadTokens)} | ${figure(s.cost)} |",
                )
            }
            appendLine()
        }
    }

    private fun StringBuilder.costRow(name: String, s: ReportCostSummary) {
        appendLine("| $name | ${s.calls} | ${figure(s.inputTokens)} | ${figure(s.outputTokens)} | ${figure(s.cacheReadTokens)} | ${figure(s.cost)} |")
    }

    private fun StringBuilder.latency(d: ReportDocument) {
        appendLine("## Latency")
        appendLine()
        appendLine("| Part | Calls | Min (ms) | Mean (ms) | Max (ms) |")
        appendLine("|---|---|---|---|---|")
        latencyRow("Agent", d.latency.agent)
        latencyRow("Judge", d.latency.judge)
        appendLine()
    }

    private fun StringBuilder.latencyRow(name: String, s: ReportLatencyStats) {
        appendLine("| $name | ${figure(s.calls)} | ${figure(s.minMillis)} | ${figure(s.meanMillis)} | ${figure(s.maxMillis)} |")
    }

    // ----- calibration ------------------------------------------------------------------------

    private fun StringBuilder.calibration(d: ReportDocument) {
        val c = d.judgeCalibration
        appendLine("## Judge calibration")
        appendLine()
        appendLine("| Item | Value |")
        appendLine("|---|---|")
        appendLine("| Status | ${if (c.notCalibrated) "NOT CALIBRATED" else c.status.name} |")
        appendLine("| Calibration run | ${if (c.calibrationRun) "yes" else "no"} |")
        appendLine("| Labels | ${figure(c.labelCount)} |")
        appendLine("| Unreviewed labels | ${figure(c.unreviewedLabelCount)} |")
        appendLine("| Rubric version | ${cell(text(c.rubricVersion))} |")
        appendLine("| Judge model | ${cell(text(c.judgeModelId))} |")
        appendLine("| Agreement rate | ${figure(c.agreementRate)} |")
        appendLine("| False approval rate | ${figure(c.falseApprovalRate)} |")
        appendLine("| False rejection rate | ${figure(c.falseRejectionRate)} |")
        appendLine("| Invalid judge outputs | ${figure(c.invalidJudgeOutputs)} |")
        appendLine()
    }

    // ----- model comparison -------------------------------------------------------------------

    private fun StringBuilder.comparison(m: ReportModelComparison) {
        appendLine("## Model comparison (P6)")
        appendLine()
        appendLine("Judge model (outside the compared set): ${text(m.judgeModelId)}")
        appendLine()
        appendLine(
            "| Rank | Model | Policy | Quality | Pass rate | Pass | Fail policy | Fail pillar | Incomplete | Not evaluated | " +
                "Agent cost | Judge cost | Quality per dollar |",
        )
        appendLine("|---|---|---|---|---|---|---|---|---|---|---|---|---|")
        m.rows.sortedBy { it.rank }.forEach { r ->
            val k = r.counts
            appendLine(
                "| ${r.rank} | ${cell(r.modelId)} | ${r.policy.status.name} | ${figure(r.quality)} | ${figure(r.passRate)} | " +
                    "${k.pass} | ${k.failPolicy} | ${k.failPillar} | ${k.incomplete} | ${k.notEvaluated} | " +
                    "${figure(r.cost.agent)} | ${figure(r.cost.judge)} | ${figure(r.qualityPerDollar)} |",
            )
        }
        appendLine()
        appendLine("### Pillar means per model")
        appendLine()
        appendLine("| Model | Pillar | Mean | Variance | Samples |")
        appendLine("|---|---|---|---|---|")
        m.rows.sortedBy { it.rank }.forEach { r ->
            r.pillars.sortedBy { it.pillar.name }.forEach { c ->
                appendLine("| ${cell(r.modelId)} | ${c.pillar.name} | ${figure(c.mean)} | ${figure(c.variance)} | ${c.samples} |")
            }
        }
        appendLine()
    }

    // ----- formatting -------------------------------------------------------------------------

    /** A figure with its label; UNAVAILABLE says so and gives the reason. */
    internal fun figure(f: ReportFigure): String = when (f.status) {
        ReportAvailability.UNAVAILABLE -> "unavailable (${cell(f.reason.orEmpty())})"
        ReportAvailability.MEASURED -> "${number(requireNotNull(f.value))} (measured)"
        ReportAvailability.ESTIMATED -> "${number(requireNotNull(f.value))} (estimated)"
    }

    private fun text(t: ReportText): String = when (t.status) {
        ReportTextStatus.PRESENT -> cell(t.value.orEmpty())
        ReportTextStatus.UNAVAILABLE -> "unavailable (${cell(t.reason.orEmpty())})"
    }

    private fun number(v: Double): String =
        if (v == Math.rint(v) && Math.abs(v) < 1e15) String.format(Locale.ROOT, "%.0f", v) else String.format(Locale.ROOT, "%.4f", v).trimEnd('0').trimEnd('.')

    /** Keeps a value on one table row. */
    private fun cell(s: String): String = s.replace("|", "\\|").replace("\r", " ").replace("\n", " ")
}
