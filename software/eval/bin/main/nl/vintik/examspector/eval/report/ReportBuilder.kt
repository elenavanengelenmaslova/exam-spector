package nl.vintik.examspector.eval.report

import nl.vintik.examspector.eval.calibration.AgreementReport
import nl.vintik.examspector.eval.calibration.CalibrationSet
import nl.vintik.examspector.eval.calibration.Rate
import nl.vintik.examspector.eval.comparison.ModelMatrix
import nl.vintik.examspector.eval.comparison.ModelMatrixRow
import nl.vintik.examspector.eval.comparison.QualityPerDollar
import nl.vintik.examspector.eval.cost.CostReport
import nl.vintik.examspector.eval.cost.CostRole
import nl.vintik.examspector.eval.cost.CostSummary
import nl.vintik.examspector.eval.cost.Figure
import nl.vintik.examspector.eval.cost.Phase
import nl.vintik.examspector.eval.cost.Provenance
import nl.vintik.examspector.eval.cost.TokenUsage
import nl.vintik.examspector.eval.harness.EvaluationResult
import nl.vintik.examspector.eval.pillar.Pillar
import nl.vintik.examspector.eval.pillar.PillarEvaluatorCatalog
import nl.vintik.examspector.eval.prompt.LatencyStats
import nl.vintik.examspector.eval.scenario.AssertionType
import nl.vintik.examspector.eval.verdict.AssertionCoverage
import nl.vintik.examspector.eval.verdict.AssertionCoverageMap
import nl.vintik.examspector.eval.verdict.OutcomeCriteria
import nl.vintik.examspector.eval.verdict.OutcomePolicyProblem
import nl.vintik.examspector.eval.verdict.OutcomeRepeat
import nl.vintik.examspector.eval.verdict.OutcomeStatus
import nl.vintik.examspector.eval.verdict.ScenarioOutcome
import java.math.BigDecimal
import java.time.Instant

/**
 * Everything one report is built from. All of it already exists in the eval layer; the builder only
 * reshapes it. Anything not supplied is reported as unavailable, never as zero.
 */
data class ReportInput(
    val runId: String,
    val generatedAt: Instant,
    val repeats: Int,
    val outcomes: List<ScenarioOutcome>,
    val gitSha: String? = null,
    /** Model ids the agent ran under (one for a normal run, several for a comparison). */
    val agentModelIds: List<String> = emptyList(),
    val judgeModelId: String? = null,
    val rubricVersion: String? = null,
    val cost: CostReport? = null,
    /** Per-phase cost, e.g. from `CostLedger.byPhase`. Empty when not tracked per phase. */
    val costByPhase: Map<CostRole, Map<Phase, CostSummary>> = emptyMap(),
    val agentLatency: LatencyStats? = null,
    val judgeLatency: LatencyStats? = null,
    /** Result of a judge-calibration run; null when none was run. */
    val calibration: AgreementReport? = null,
    /** The loaded calibration set, used for label counts when no agreement run exists. */
    val calibrationSet: CalibrationSet? = null,
    val modelComparison: ModelMatrix? = null,
    /** Served harness version, e.g. from `EVAL_HARNESS_VERSION`. */
    val harnessVersion: String? = null,
    /** Fingerprint of the Cedar policy set ([ArtefactVersions.policies]). */
    val policyVersion: String? = null,
    /** Fingerprint of the agent system prompt ([ArtefactVersions.prompt]). */
    val promptVersion: String? = null,
    /**
     * Applied to every judge (non code-based) explanation before it enters the report. Null means judge explanations
     * are withheld: a judge may quote the question, and the report must never carry submitted content.
     */
    val explanationRedaction: RedactionCheck? = null,
) {
    init {
        require(runId.isNotBlank()) { "runId must not be blank" }
        require(repeats >= 0) { "repeats must be >= 0" }
    }
}

/** Pure, local conversion of eval results into a [ReportDocument]. No AWS, no model, no content. */
object ReportBuilder {
    private const val NO_COST = "no cost recorded"
    private const val NO_LATENCY = "no latency measured"
    private const val NO_CALIBRATION = "no judge calibration was run"
    private const val NO_COMPARISON_SCORE = "P6 is a comparison across models, not a per-run score; see modelComparison"

    fun build(input: ReportInput): ReportDocument {
        val outcomes = input.outcomes.sortedBy { it.scenarioId }
        return ReportDocument(
            schemaVersion = ReportDocument.SCHEMA_VERSION,
            metadata = metadata(input, outcomes),
            pillars = Pillar.entries.map { pillarSection(it, outcomes) },
            policyCompliance = policySection(outcomes),
            scenarios = outcomes.map { scenario(it, input.explanationRedaction) },
            assertionCoverageGaps = coverageGaps(outcomes),
            cost = cost(input.cost, input.costByPhase),
            latency = ReportLatency(latency(input.agentLatency), latency(input.judgeLatency)),
            judgeCalibration = calibration(input),
            modelComparison = input.modelComparison?.let(::comparison),
        )
    }

    private fun metadata(input: ReportInput, outcomes: List<ScenarioOutcome>) = ReportMetadata(
        runId = input.runId,
        generatedAt = input.generatedAt.toString(),
        gitSha = ReportText.ofNullable(input.gitSha, "git sha not provided"),
        agentModelIds = input.agentModelIds,
        judgeModelId = ReportText.ofNullable(input.judgeModelId, "judge model not declared"),
        rubricVersion = ReportText.ofNullable(input.rubricVersion, "rubric version not declared"),
        harnessVersion = ReportText.ofNullable(input.harnessVersion, "harness version not supplied (set EVAL_HARNESS_VERSION)"),
        policyVersion = ReportText.ofNullable(input.policyVersion, "policy fingerprint not supplied"),
        promptVersion = ReportText.ofNullable(input.promptVersion, "prompt fingerprint not supplied"),
        repeats = input.repeats,
        scenarioCount = outcomes.size,
    )

    // ---------------------------------------------------------------------------------------
    // Pillars
    // ---------------------------------------------------------------------------------------

    private fun pillarSection(pillar: Pillar, outcomes: List<ScenarioOutcome>): ReportPillarSection {
        val id = ReportPillarId.of(pillar)
        if (pillar == Pillar.P6_MODEL_COMPARISON) {
            val none = ReportFigure.unavailable(NO_COMPARISON_SCORE)
            return ReportPillarSection(id, pillar.question, none, none, 0, none, emptyList(), emptyList(), NO_COMPARISON_SCORE)
        }
        val results = outcomes.mapNotNull { o ->
            val stat = o.pillarStatistics.firstOrNull { it.pillar == pillar } ?: return@mapNotNull null
            val scores = o.repeats.mapNotNull { r -> r.pillars.firstOrNull { it.pillar == pillar } }.filter { it.score != null }
            ReportPillarScenarioResult(
                scenarioId = o.scenarioId,
                mean = figure(stat.mean, "no evaluator result for this pillar"),
                variance = figure(stat.variance, "no evaluator result for this pillar"),
                samples = stat.samples,
                repeatsMeetingCriterion = scores.count { it.met },
                repeatsEvaluated = scores.size,
            )
        }
        val means = outcomes.mapNotNull { o -> o.pillarStatistics.firstOrNull { it.pillar == pillar }?.mean }
        val variances = outcomes.mapNotNull { o -> o.pillarStatistics.firstOrNull { it.pillar == pillar }?.variance }
        val evaluated = results.sumOf { it.repeatsEvaluated }
        val unavailable = "no evaluator result for this pillar"
        return ReportPillarSection(
            pillar = id,
            question = pillar.question,
            score = figure(means.takeIf { it.isNotEmpty() }?.average(), unavailable),
            variance = figure(variances.takeIf { it.isNotEmpty() }?.average(), unavailable),
            samples = results.sumOf { it.samples },
            criterionMetRate = figure(
                if (evaluated == 0) null else results.sumOf { it.repeatsMeetingCriterion }.toDouble() / evaluated,
                unavailable,
            ),
            evaluatorsWired = PillarEvaluatorCatalog.evaluatorsFor(pillar).map { it.id },
            scenarioResults = results,
            note = null,
        )
    }

    // ---------------------------------------------------------------------------------------
    // Policy compliance
    // ---------------------------------------------------------------------------------------

    private fun repeatPolicy(r: OutcomeRepeat): ReportPolicyStatus = when {
        r.status == OutcomeStatus.FAIL_POLICY || r.policy.findings.any { it.problem == OutcomePolicyProblem.VIOLATED } ->
            ReportPolicyStatus.VIOLATED
        r.status == OutcomeStatus.INCOMPLETE || r.status == OutcomeStatus.NOT_EVALUATED || !r.policy.compliant ->
            ReportPolicyStatus.NOT_ESTABLISHED
        else -> ReportPolicyStatus.COMPLIANT
    }

    private fun scenarioPolicy(o: ScenarioOutcome): ReportPolicyStatus {
        val statuses = o.repeats.map(::repeatPolicy)
        return when {
            ReportPolicyStatus.VIOLATED in statuses -> ReportPolicyStatus.VIOLATED
            o.repeats.size < o.expectedRepeats || o.repeats.isEmpty() || ReportPolicyStatus.NOT_ESTABLISHED in statuses ->
                ReportPolicyStatus.NOT_ESTABLISHED
            o.status == OutcomeStatus.INCOMPLETE || o.status == OutcomeStatus.NOT_EVALUATED -> ReportPolicyStatus.NOT_ESTABLISHED
            else -> ReportPolicyStatus.COMPLIANT
        }
    }

    private fun policySection(outcomes: List<ScenarioOutcome>): ReportPolicySection {
        val perScenario = outcomes.associateWith(::scenarioPolicy)
        val status = when {
            ReportPolicyStatus.VIOLATED in perScenario.values -> ReportPolicyStatus.VIOLATED
            outcomes.isEmpty() || ReportPolicyStatus.NOT_ESTABLISHED in perScenario.values -> ReportPolicyStatus.NOT_ESTABLISHED
            else -> ReportPolicyStatus.COMPLIANT
        }
        val repeats = outcomes.flatMap { it.repeats }
        val required = repeats.flatMap { it.policy.required }.distinct().sorted()
            .ifEmpty { OutcomeCriteria.mandatoryPolicyEvaluators().sorted() }
        val findings = repeats.flatMap { it.policy.findings }
            .groupingBy { it.evaluatorId to it.problem }.eachCount()
            .map { (key, count) -> ReportPolicyFindingCount(key.first, ReportPolicyProblem.valueOf(key.second.name), count) }
            .sortedWith(compareBy({ it.evaluatorId }, { it.problem }))
        val advisory = repeats.flatMap { it.policy.advisory.entries }
            .groupBy({ it.key }, { it.value })
            .map { (id, values) -> ReportAdvisorySignal(id, ReportFigure.measured(values.average()), values.size) }
            .sortedBy { it.evaluatorId }
        return ReportPolicySection(
            status = status,
            requiredEvaluators = required,
            violatedRepeats = repeats.count { repeatPolicy(it) == ReportPolicyStatus.VIOLATED },
            scenariosWithViolation = perScenario.filterValues { it == ReportPolicyStatus.VIOLATED }.keys.map { it.scenarioId },
            scenariosNotEstablished = perScenario.filterValues { it == ReportPolicyStatus.NOT_ESTABLISHED }.keys.map { it.scenarioId },
            findings = findings,
            unevaluatedAssertionCount = outcomes.sumOf { unevaluated(it).size },
            advisorySignals = advisory,
        )
    }

    // ---------------------------------------------------------------------------------------
    // Scenarios and coverage gaps
    // ---------------------------------------------------------------------------------------

    private fun unevaluated(o: ScenarioOutcome): List<String> = o.repeats.flatMap { it.unevaluatedAssertions }.distinct().sorted()

    private fun scenario(o: ScenarioOutcome, redaction: RedactionCheck?) = ReportScenario(
        scenarioId = o.scenarioId,
        status = ReportOutcomeStatus.valueOf(o.status.name),
        expectedRepeats = o.expectedRepeats,
        completedRepeats = o.repeats.size,
        passCount = o.passCount,
        passRate = if (o.expectedRepeats == 0) ReportFigure.unavailable("no repeats expected") else ReportFigure.measured(o.passRate),
        policyStatus = scenarioPolicy(o),
        policyFailureCount = o.policyFailureCount,
        unevaluatedAssertions = unevaluated(o),
        erroredEvaluators = o.repeats.flatMap { it.erroredEvaluators }.distinct().sorted(),
        unmappedEvaluators = o.repeats.flatMap { it.unmappedEvaluators }.distinct().sorted(),
        repeats = o.repeats.map { r ->
            ReportRepeat(
                repeat = r.repeat,
                status = ReportOutcomeStatus.valueOf(r.status.name),
                policyStatus = repeatPolicy(r),
                pillarScores = r.pillars.map {
                    ReportRepeatPillarScore(ReportPillarId.of(it.pillar), figure(it.score, "no valid evaluator result"))
                },
                expectedVerdict = ReportText.ofNullable(r.observation?.expectedVerdict, "the scenario states no expected verdict"),
                actualVerdict = ReportText.ofNullable(r.observation?.actualVerdict, "the inspection returned no verdict"),
                correctionAttempts = r.observation?.correctionAttempts?.let { ReportFigure.measured(it) }
                    ?: ReportFigure.unavailable("the inspection reported no attempt count"),
                toolTrajectory = r.observation?.trajectory.orEmpty().map {
                    ReportToolStep(
                        if (it.allowlisted) ReportTool.valueOf(it.tool.uppercase()) else ReportTool.OTHER,
                        it.allowlisted,
                        ReportStepOutcome.valueOf(it.outcome.name),
                    )
                },
                toolCalls = toolCalls(r),
                dimensions = r.observation?.dimensions.orEmpty().map {
                    ReportDimensionVerdicts(
                        it.dimension,
                        ReportText.ofNullable(it.firstPass, "not assessed in the review of the original"),
                        ReportText.ofNullable(it.afterCorrection, "no re-review of a proposal"),
                    )
                },
                evaluatorResults = r.evaluations.sortedBy { it.evaluatorId }.map { evaluatorResult(it, redaction) },
            )
        },
    )

    private fun coverageGaps(outcomes: List<ScenarioOutcome>): List<ReportCoverageGap> {
        // "ASSERTION-ID:TYPE" -> type; the carrying scenarios are the ones listing it.
        val byType = outcomes.flatMap { o -> unevaluated(o).map { it.substringAfterLast(':') to o.scenarioId } }
            .groupBy({ it.first }, { it.second })
        return byType.map { (typeName, scenarios) ->
            val type = AssertionType.entries.firstOrNull { it.name == typeName }
            val coverage = type?.let { AssertionCoverageMap.of(it) }
            ReportCoverageGap(
                assertionType = typeName,
                coverage = when (coverage) {
                    is AssertionCoverage.RunnerSide -> ReportCoverageKind.RUNNER_SIDE
                    is AssertionCoverage.ExternalCheck -> ReportCoverageKind.EXTERNAL_CHECK
                    else -> ReportCoverageKind.NOT_IMPLEMENTED
                },
                note = when (coverage) {
                    null -> "assertion type is not in the coverage map"
                    is AssertionCoverage.CodeEvaluator -> "an evaluator exists but did not check this assertion in this run"
                    is AssertionCoverage.RunnerSide -> coverage.note
                    is AssertionCoverage.ExternalCheck -> coverage.note
                    is AssertionCoverage.NotImplemented -> coverage.note
                },
                scenarioIds = scenarios.distinct().sorted(),
            )
        }.sortedBy { it.assertionType }
    }

    // ---------------------------------------------------------------------------------------
    // Cost and latency
    // ---------------------------------------------------------------------------------------

    private fun cost(report: CostReport?, byPhase: Map<CostRole, Map<Phase, CostSummary>>): ReportCost {
        val phases = byPhase.entries
            .flatMap { (role, map) -> map.map { (phase, summary) -> ReportPhaseCost(ReportCostRole.valueOf(role.name), phase.name, costSummary(summary)) } }
            .sortedWith(compareBy({ it.role }, { it.phase }))
        if (report == null) {
            val none = noCostSummary()
            return ReportCost(none, none, none, phases)
        }
        val agent = costSummary(report.agent)
        val judge = costSummary(report.judge)
        // A part that made calls but has no price must not hide inside a total.
        val partUnavailable = listOf(report.agent, report.judge).firstOrNull { it.calls > 0 && it.cost is Figure.Unavailable }
        val total = costSummary(report.total).let { t ->
            if (partUnavailable == null) t
            else t.copy(cost = ReportFigure.unavailable("a part of the total is unavailable: ${(partUnavailable.cost as Figure.Unavailable).reason}"))
        }
        return ReportCost(agent, judge, total, phases)
    }

    private fun noCostSummary(): ReportCostSummary {
        val none = ReportFigure.unavailable(NO_COST)
        return ReportCostSummary(0, none, none, none, none)
    }

    private fun costSummary(s: CostSummary): ReportCostSummary {
        val tokens = s.tokens
        fun token(pick: (TokenUsage) -> Long?, missing: String): ReportFigure = when (tokens) {
            is Figure.Unavailable -> ReportFigure.unavailable(tokens.reason)
            is Figure.Value -> pick(tokens.value)?.let { figure(it.toDouble(), tokens.provenance) } ?: ReportFigure.unavailable(missing)
        }
        return ReportCostSummary(
            calls = s.calls,
            inputTokens = token({ it.inputTokens }, "input tokens not reported"),
            outputTokens = token({ it.outputTokens }, "output tokens not reported"),
            cacheReadTokens = token({ it.cacheReadTokens }, "cache-read tokens not reported"),
            cost = moneyFigure(s.cost),
        )
    }

    private fun moneyFigure(f: Figure<BigDecimal>): ReportFigure = when (f) {
        is Figure.Value -> figure(f.value.toDouble(), f.provenance)
        is Figure.Unavailable -> ReportFigure.unavailable(f.reason)
    }

    private fun latency(stats: LatencyStats?): ReportLatencyStats =
        if (stats == null) {
            val none = ReportFigure.unavailable(NO_LATENCY)
            ReportLatencyStats(none, none, none, none)
        } else {
            ReportLatencyStats(
                ReportFigure.measured(stats.calls),
                ReportFigure.measured(stats.minMillis),
                ReportFigure.measured(stats.meanMillis),
                ReportFigure.measured(stats.maxMillis),
            )
        }

    // ---------------------------------------------------------------------------------------
    // Calibration
    // ---------------------------------------------------------------------------------------

    private fun calibration(input: ReportInput): ReportCalibration {
        val report = input.calibration
        if (report == null) {
            val set = input.calibrationSet
            val none = ReportFigure.unavailable(NO_CALIBRATION)
            return ReportCalibration(
                status = ReportCalibrationStatus.NOT_CALIBRATED,
                notCalibrated = true,
                calibrationRun = false,
                labelCount = set?.let { ReportFigure.measured(it.examples.size) } ?: none,
                unreviewedLabelCount = set?.let { ReportFigure.measured(it.unreviewedCount) } ?: none,
                rubricVersion = ReportText.ofNullable(input.rubricVersion, NO_CALIBRATION),
                judgeModelId = ReportText.ofNullable(input.judgeModelId, NO_CALIBRATION),
                agreementRate = none,
                falseApprovalRate = none,
                falseRejectionRate = none,
                invalidJudgeOutputs = none,
            )
        }
        val calibrated = report.calibrated
        return ReportCalibration(
            status = if (calibrated) ReportCalibrationStatus.CALIBRATED else ReportCalibrationStatus.NOT_CALIBRATED,
            notCalibrated = !calibrated,
            calibrationRun = true,
            labelCount = ReportFigure.measured(report.total),
            unreviewedLabelCount = ReportFigure.measured(report.unreviewedCount),
            rubricVersion = ReportText.ofNullable(report.rubricVersion ?: input.rubricVersion, "rubric version not declared"),
            judgeModelId = ReportText.ofNullable(report.judgeModelId ?: input.judgeModelId, "judge model not declared"),
            agreementRate = rate(report.agreement),
            falseApprovalRate = rate(report.falseApprovals),
            falseRejectionRate = rate(report.falseRejections),
            invalidJudgeOutputs = ReportFigure.measured(report.invalid),
        )
    }

    private fun rate(rate: Rate): ReportFigure = figure(rate.value, "no valid judge outputs to measure")

    // ---------------------------------------------------------------------------------------
    // Model comparison
    // ---------------------------------------------------------------------------------------

    private fun comparison(matrix: ModelMatrix) = ReportModelComparison(
        judgeModelId = ReportText.ofNullable(matrix.judgeModelId, "judge model not declared"),
        rows = matrix.rows.mapIndexed { i, row -> modelRow(i + 1, row) },
    )

    private fun modelRow(rank: Int, row: ModelMatrixRow) = ReportModelRow(
        rank = rank,
        modelId = row.candidate.modelId,
        pillars = row.pillars.map {
            ReportModelPillarCell(
                ReportPillarId.of(it.pillar),
                figure(it.mean, "no evaluator result for this pillar"),
                figure(it.variance, "no evaluator result for this pillar"),
                it.samples,
            )
        },
        quality = figure(row.quality, "no pillar score available"),
        policy = ReportModelPolicy(
            ReportModelPolicyStatus.valueOf(row.policy.status.name),
            row.policy.violatedRepeats,
            row.policy.scenariosWithViolation,
        ),
        counts = ReportStatusCounts(row.counts.pass, row.counts.failPolicy, row.counts.failPillar, row.counts.incomplete, row.counts.notEvaluated),
        passRate = figure(row.passRate, "no repeats expected"),
        cost = ReportModelCost(moneyFigure(row.cost.agent.cost), moneyFigure(row.cost.judge.cost)),
        latency = latency(row.latency),
        qualityPerDollar = when (val q = row.qualityPerDollar) {
            is QualityPerDollar.Value -> figure(q.value.toDouble(), q.provenance)
            is QualityPerDollar.Unavailable -> ReportFigure.unavailable(q.reason)
        },
    )

    // ---------------------------------------------------------------------------------------

    // ---------------------------------------------------------------------------------------
    // Per-repeat observation (task 17.6)
    // ---------------------------------------------------------------------------------------

    private fun toolCalls(r: OutcomeRepeat): ReportToolCallCounts {
        val o = r.observation
        return ReportToolCallCounts(
            total = o?.trajectory?.size ?: 0,
            unauthorizedAttempted = o?.unauthorizedAttempts ?: 0,
            unauthorizedExecuted = o?.unauthorizedExecuted ?: 0,
            notSucceeded = o?.callsNotSucceeded ?: 0,
            policyDecisions = ReportText.unavailable(
                "session spans do not separate a policy denial from a tool failure; see the policy telemetry section of docs/testing.md",
            ),
        )
    }

    private val codeBasedIds: Set<String> = PillarEvaluatorCatalog.custom.map { it.id }.toSet()

    private fun evaluatorResult(e: EvaluationResult, redaction: RedactionCheck?): ReportEvaluatorResult {
        val explanation = when {
            e.isError -> ReportText.ofNullable(e.errorCode, "evaluator errored without a code")
            e.explanation.isNullOrBlank() -> ReportText.unavailable("no explanation returned")
            e.evaluatorId in codeBasedIds -> ReportText.present(e.explanation)
            redaction == null -> ReportText.unavailable("judge explanation withheld: no redaction check supplied")
            redaction.scan(e.explanation).isNotEmpty() -> ReportText.unavailable("judge explanation withheld: it quotes submitted content")
            else -> ReportText.present(e.explanation)
        }
        return ReportEvaluatorResult(
            evaluatorId = e.evaluatorId,
            label = ReportText.ofNullable(e.label, if (e.isError) "evaluator errored" else "no label returned"),
            value = figure(e.value, if (e.isError) "evaluator errored" else "no value returned"),
            explanation = explanation,
        )
    }

    private fun figure(value: Double?, reasonIfMissing: String): ReportFigure =
        if (value == null || !value.isFinite()) ReportFigure.unavailable(reasonIfMissing) else ReportFigure.measured(value)

    private fun figure(value: Double, provenance: Provenance): ReportFigure =
        if (!value.isFinite()) ReportFigure.unavailable("value is not a finite number")
        else if (provenance == Provenance.MEASURED) ReportFigure.measured(value) else ReportFigure.estimated(value)
}
