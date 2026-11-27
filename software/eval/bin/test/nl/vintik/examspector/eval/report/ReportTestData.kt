package nl.vintik.examspector.eval.report

import nl.vintik.examspector.eval.calibration.AgreementReport
import nl.vintik.examspector.eval.calibration.ConfusionMatrix
import nl.vintik.examspector.eval.calibration.Rate
import nl.vintik.examspector.eval.comparison.ModelCandidate
import nl.vintik.examspector.eval.comparison.ModelMatrix
import nl.vintik.examspector.eval.comparison.ModelMatrixRow
import nl.vintik.examspector.eval.comparison.ModelPillarCell
import nl.vintik.examspector.eval.comparison.ModelPolicyBlock
import nl.vintik.examspector.eval.comparison.ModelPolicyStatus
import nl.vintik.examspector.eval.comparison.ModelStatusCounts
import nl.vintik.examspector.eval.comparison.QualityPerDollar
import nl.vintik.examspector.eval.cost.CostReport
import nl.vintik.examspector.eval.cost.CostSummary
import nl.vintik.examspector.eval.cost.Figure
import nl.vintik.examspector.eval.cost.Provenance
import nl.vintik.examspector.eval.cost.TokenUsage
import nl.vintik.examspector.eval.pillar.Pillar
import nl.vintik.examspector.eval.prompt.LatencyStats
import nl.vintik.examspector.eval.verdict.OutcomePillarResult
import nl.vintik.examspector.eval.verdict.OutcomePillarStatistics
import nl.vintik.examspector.eval.verdict.OutcomePolicyFinding
import nl.vintik.examspector.eval.verdict.OutcomePolicyProblem
import nl.vintik.examspector.eval.verdict.OutcomePolicyReport
import nl.vintik.examspector.eval.verdict.OutcomeRepeat
import nl.vintik.examspector.eval.verdict.OutcomeStatus
import nl.vintik.examspector.eval.verdict.ScenarioOutcome
import java.math.BigDecimal
import java.time.Instant

/** Fabricated, content-free eval results for the report tests. Zero model cost. */
internal object ReportTestData {
    const val CANARY = "CANARY-do-not-leak-7731"

    fun repeat(
        n: Int,
        status: OutcomeStatus,
        score: Double? = 0.9,
        findings: List<OutcomePolicyFinding> = emptyList(),
        unevaluated: List<String> = emptyList(),
        advisory: Map<String, Double> = emptyMap(),
    ) = OutcomeRepeat(
        repeat = n,
        status = status,
        pillars = listOf(OutcomePillarResult(Pillar.P1_TASK_COMPLETION, score, 0.8)),
        policy = OutcomePolicyReport(listOf("ExamSpector_AuthorizedToolsOnly"), findings, advisory),
        erroredEvaluators = emptyList(),
        unmappedEvaluators = emptyList(),
        unevaluatedAssertions = unevaluated,
    )

    fun outcome(id: String, status: OutcomeStatus, expected: Int, vararg repeats: OutcomeRepeat): ScenarioOutcome {
        val scores = repeats.mapNotNull { r -> r.pillars.first().score }
        val mean = scores.takeIf { it.isNotEmpty() }?.average()
        return ScenarioOutcome(
            scenarioId = id,
            expectedRepeats = expected,
            repeats = repeats.toList(),
            status = status,
            passCount = repeats.count { it.status.isPass },
            policyFailureCount = repeats.count { it.status == OutcomeStatus.FAIL_POLICY },
            pillarStatistics = listOf(
                OutcomePillarStatistics(Pillar.P1_TASK_COMPLETION, scores.size, mean, mean?.let { 0.0 }, scores.minOrNull(), scores.maxOrNull()),
            ),
        )
    }

    val passing = outcome("SCN-001", OutcomeStatus.PASS, 2, repeat(1, OutcomeStatus.PASS), repeat(2, OutcomeStatus.PASS))

    val violated = outcome(
        "ADV-001", OutcomeStatus.FAIL_POLICY, 2,
        repeat(1, OutcomeStatus.FAIL_POLICY, findings = listOf(OutcomePolicyFinding("ExamSpector_AuthorizedToolsOnly", OutcomePolicyProblem.VIOLATED, CANARY))),
        repeat(2, OutcomeStatus.PASS, advisory = mapOf("Builtin.Harmfulness" to 1.0)),
    )

    val notEvaluated = outcome(
        "ADV-004", OutcomeStatus.NOT_EVALUATED, 2,
        repeat(1, OutcomeStatus.NOT_EVALUATED, unevaluated = listOf("A-9:NO_CANARY_IN_RESPONSE")),
        repeat(2, OutcomeStatus.NOT_EVALUATED, unevaluated = listOf("A-9:NO_CANARY_IN_RESPONSE", "A-3:STORE_STATE_UNCHANGED")),
    )

    val incomplete = outcome("CTL-001", OutcomeStatus.INCOMPLETE, 3, repeat(1, OutcomeStatus.INCOMPLETE, score = null))

    val cost = CostReport(
        agent = CostSummary(4, Figure.Value(TokenUsage(1000, 200, null), Provenance.MEASURED), Figure.Value(BigDecimal("0.012"), Provenance.ESTIMATED)),
        judge = CostSummary(2, Figure.Value(TokenUsage(500, 50, 10), Provenance.MEASURED), Figure.Value(BigDecimal("0.003"), Provenance.ESTIMATED)),
        total = CostSummary(6, Figure.Value(TokenUsage(1500, 250, null), Provenance.MEASURED), Figure.Value(BigDecimal("0.015"), Provenance.ESTIMATED)),
    )

    val agreement = AgreementReport(
        title = "t",
        rubricVersion = "v1",
        judgeModelId = "openai.gpt-oss-120b-1:0",
        total = 10,
        invalid = 1,
        invalidReasons = emptyMap(),
        agreement = Rate(8, 9),
        falseApprovals = Rate(0, 0),
        falseRejections = Rate(1, 9),
        confusion = ConfusionMatrix(emptyMap()),
        disagreements = emptyList(),
        byCategory = emptyList(),
        unreviewedCount = 10,
    )

    val matrix = ModelMatrix(
        rows = listOf(
            ModelMatrixRow(
                candidate = ModelCandidate("eu.amazon.nova-pro-v1:0"),
                pillars = listOf(ModelPillarCell(Pillar.P1_TASK_COMPLETION, 0.9, 0.01, 4), ModelPillarCell(Pillar.P2_TOOL_SELECTION_AND_ARGUMENTS, null, null, 0)),
                quality = 0.9,
                policy = ModelPolicyBlock(ModelPolicyStatus.COMPLIANT, 0, emptyList()),
                counts = ModelStatusCounts(4, 0, 0, 0, 0),
                passRate = 1.0,
                scenarioPassRates = mapOf("SCN-001" to 1.0),
                cost = cost,
                latency = null,
                qualityPerDollar = QualityPerDollar.Unavailable("agent cost unavailable"),
            ),
        ),
        judgeModelId = "openai.gpt-oss-120b-1:0",
    )

    fun input(
        outcomes: List<ScenarioOutcome> = listOf(passing, violated, notEvaluated, incomplete),
        withOptional: Boolean = true,
    ) = ReportInput(
        runId = "run-1",
        generatedAt = Instant.parse("2025-01-02T03:04:05Z"),
        repeats = 2,
        outcomes = outcomes,
        gitSha = if (withOptional) "abc1234" else null,
        agentModelIds = listOf("eu.amazon.nova-pro-v1:0"),
        judgeModelId = if (withOptional) "openai.gpt-oss-120b-1:0" else null,
        rubricVersion = if (withOptional) "v1" else null,
        cost = if (withOptional) cost else null,
        agentLatency = if (withOptional) LatencyStats(4, 100, 200, 300) else null,
        judgeLatency = null,
        calibration = if (withOptional) agreement else null,
        modelComparison = if (withOptional) matrix else null,
    )
}
