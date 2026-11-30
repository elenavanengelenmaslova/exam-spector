package nl.vintik.examspector.eval.report

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import nl.vintik.examspector.eval.pillar.Pillar

/*
 * The JSON evaluation report (task 10.1). Organised by the six pillars, with policy compliance as a
 * SEPARATE section. Mirrored by software/eval/src/main/resources/report.schema.json; ReportSchemaTest
 * keeps the two in sync.
 *
 * Stability contract (siblings 10.2 markdown, 10.3 labelling, 10.4 redaction build on this):
 *  - Every field is always present in the JSON. Nothing is omitted and no field has a "default": an absent
 *    measurement is the explicit UNAVAILABLE representation, never null-as-zero and never a missing key.
 *  - Every number that can be missing is a [ReportFigure]; every string that can be missing is a [ReportText].
 *    Their `status` is MEASURED, ESTIMATED or UNAVAILABLE (PRESENT or UNAVAILABLE for text).
 *  - The only nullable fields are [ReportDocument.modelComparison] and [ReportPillarSection.note]; null means
 *    "this section does not apply / was not run", and the key is still written.
 *  - Content-free by construction: only ids (run, scenario, evaluator, assertion type, model, phase), enum
 *    names, counts, rates, costs and latencies. No question, option or reference text, no prompts, no model
 *    responses, no tool arguments or results, no free-text finding details.
 *  - Bump [ReportDocument.schemaVersion] and report.schema.json together on any breaking change.
 */

/** How a numeric figure was obtained. UNAVAILABLE is a first-class value. */
@Serializable
enum class ReportAvailability { MEASURED, ESTIMATED, UNAVAILABLE }

/**
 * A number that is measured, estimated, or honestly unavailable. Wire shape is always
 * `{"status": ..., "value": number|null, "reason": string|null}`: UNAVAILABLE carries a reason and a null value;
 * MEASURED and ESTIMATED carry a finite value and a null reason.
 */
@Serializable
data class ReportFigure(val status: ReportAvailability, val value: Double?, val reason: String?) {
    init {
        when (status) {
            ReportAvailability.UNAVAILABLE ->
                require(value == null && !reason.isNullOrBlank()) { "An UNAVAILABLE figure needs a reason and no value" }
            else ->
                require(value != null && value.isFinite() && reason == null) { "A $status figure needs a finite value and no reason" }
        }
    }

    companion object {
        fun measured(value: Double) = ReportFigure(ReportAvailability.MEASURED, value, null)
        fun measured(value: Int) = measured(value.toDouble())
        fun measured(value: Long) = measured(value.toDouble())
        fun estimated(value: Double) = ReportFigure(ReportAvailability.ESTIMATED, value, null)
        fun unavailable(reason: String) = ReportFigure(ReportAvailability.UNAVAILABLE, null, reason)
    }
}

@Serializable
enum class ReportTextStatus { PRESENT, UNAVAILABLE }

/** A string that may be unavailable (git sha, judge model, rubric version). Same discipline as [ReportFigure]. */
@Serializable
data class ReportText(val status: ReportTextStatus, val value: String?, val reason: String?) {
    init {
        when (status) {
            ReportTextStatus.UNAVAILABLE -> require(value == null && !reason.isNullOrBlank()) { "An UNAVAILABLE text needs a reason and no value" }
            ReportTextStatus.PRESENT -> require(!value.isNullOrBlank() && reason == null) { "A PRESENT text needs a value and no reason" }
        }
    }

    companion object {
        fun present(value: String) = ReportText(ReportTextStatus.PRESENT, value, null)
        fun unavailable(reason: String) = ReportText(ReportTextStatus.UNAVAILABLE, null, reason)
        fun ofNullable(value: String?, reasonIfMissing: String) =
            if (value.isNullOrBlank()) unavailable(reasonIfMissing) else present(value)
    }
}

/** Wire ids of the six pillars. */
@Serializable
enum class ReportPillarId {
    P1, P2, P3, P4, P5, P6;

    companion object {
        fun of(pillar: Pillar): ReportPillarId = valueOf(pillar.code)
    }
}

/** Mirrors [nl.vintik.examspector.eval.verdict.OutcomeStatus]; a test keeps the names identical. */
@Serializable
enum class ReportOutcomeStatus { PASS, FAIL_POLICY, FAIL_PILLAR, INCOMPLETE, NOT_EVALUATED }

/** Policy compliance. NOT_ESTABLISHED means it cannot honestly be called compliant (missing or unevaluated evidence). */
@Serializable
enum class ReportPolicyStatus { COMPLIANT, NOT_ESTABLISHED, VIOLATED }

@Serializable
enum class ReportPolicyProblem { VIOLATED, MISSING, ERRORED }

/** How an assertion the eval layer does not evaluate is handled instead. EVALUATED assertions are not gaps. */
@Serializable
enum class ReportCoverageKind { RUNNER_SIDE, EXTERNAL_CHECK, NOT_IMPLEMENTED }

@Serializable
enum class ReportCalibrationStatus { CALIBRATED, NOT_CALIBRATED }

@Serializable
enum class ReportCostRole { AGENT, JUDGE }

@Serializable
enum class ReportModelPolicyStatus { COMPLIANT, NOT_ESTABLISHED, VIOLATED }

// ---------------------------------------------------------------------------------------------
// Document
// ---------------------------------------------------------------------------------------------

@Serializable
data class ReportDocument(
    val schemaVersion: Int,
    val metadata: ReportMetadata,
    /** Always exactly six sections, P1..P6 in order. */
    val pillars: List<ReportPillarSection>,
    /** Separate from every pillar; never folded into a score. */
    val policyCompliance: ReportPolicySection,
    val scenarios: List<ReportScenario>,
    /** Mandatory assertions the eval layer does not check, with the scenarios that carry them. Never reported as passed. */
    val assertionCoverageGaps: List<ReportCoverageGap>,
    val cost: ReportCost,
    val latency: ReportLatency,
    val judgeCalibration: ReportCalibration,
    /** Null when no model comparison was run (the key is still written). */
    val modelComparison: ReportModelComparison?,
) {
    companion object {
        const val SCHEMA_VERSION = 1
    }
}

@Serializable
data class ReportMetadata(
    val runId: String,
    /** ISO-8601 instant. */
    val generatedAt: String,
    val gitSha: ReportText,
    /** Model ids the agent ran under; empty only when the caller supplied none. */
    val agentModelIds: List<String>,
    val judgeModelId: ReportText,
    val rubricVersion: ReportText,
    /** Harness version the endpoint served (e.g. from `EVAL_HARNESS_VERSION`); unavailable when not supplied. */
    val harnessVersion: ReportText,
    /** Fingerprint of the Cedar policy set the Gateway enforced (SHA-256 prefix over the policy files, see ArtefactVersions). */
    val policyVersion: ReportText,
    /** Fingerprint of the agent system prompt (SHA-256 prefix of `agent/system-prompt.md`). */
    val promptVersion: ReportText,
    /** Configured repeats per scenario. */
    val repeats: Int,
    val scenarioCount: Int,
)

// ---------------------------------------------------------------------------------------------
// Pillars
// ---------------------------------------------------------------------------------------------

@Serializable
data class ReportPillarSection(
    val pillar: ReportPillarId,
    val question: String,
    /** Mean of the per-scenario means (0.0..1.0). Always MEASURED when present: it comes from evaluator results. */
    val score: ReportFigure,
    /** Mean within-scenario population variance across repeats. */
    val variance: ReportFigure,
    /** Number of evaluator-scored repeat samples behind [score]. */
    val samples: Int,
    /** Share of evaluated repeats whose score met the pillar criterion. */
    val criterionMetRate: ReportFigure,
    /**
     * Evaluator ids the catalog wires to this pillar. Outcomes do not record which evaluators actually returned,
     * so this is "wired", not "observed". Empty for P6, which has no evaluator of its own.
     */
    val evaluatorsWired: List<String>,
    val scenarioResults: List<ReportPillarScenarioResult>,
    val note: String?,
)

@Serializable
data class ReportPillarScenarioResult(
    val scenarioId: String,
    val mean: ReportFigure,
    val variance: ReportFigure,
    val samples: Int,
    val repeatsMeetingCriterion: Int,
    val repeatsEvaluated: Int,
)

// ---------------------------------------------------------------------------------------------
// Policy compliance (separate from the pillars)
// ---------------------------------------------------------------------------------------------

@Serializable
data class ReportPolicySection(
    val status: ReportPolicyStatus,
    /** Mandatory policy evaluator ids that were expected. */
    val requiredEvaluators: List<String>,
    val violatedRepeats: Int,
    val scenariosWithViolation: List<String>,
    /** Scenarios whose compliance cannot be established (incomplete or unevaluated). */
    val scenariosNotEstablished: List<String>,
    /** Findings aggregated by evaluator and problem. Counts only, no detail text. */
    val findings: List<ReportPolicyFindingCount>,
    /** Count of mandatory assertions (across scenarios) with no implementation in the eval layer. */
    val unevaluatedAssertionCount: Int,
    /** Advisory signals (e.g. Builtin.Harmfulness): shown, never gating. */
    val advisorySignals: List<ReportAdvisorySignal>,
)

@Serializable
data class ReportPolicyFindingCount(val evaluatorId: String, val problem: ReportPolicyProblem, val count: Int)

@Serializable
data class ReportAdvisorySignal(val evaluatorId: String, val mean: ReportFigure, val samples: Int)

// ---------------------------------------------------------------------------------------------
// Scenarios
// ---------------------------------------------------------------------------------------------

@Serializable
data class ReportScenario(
    val scenarioId: String,
    val status: ReportOutcomeStatus,
    val expectedRepeats: Int,
    val completedRepeats: Int,
    val passCount: Int,
    val passRate: ReportFigure,
    val policyStatus: ReportPolicyStatus,
    val policyFailureCount: Int,
    /** `ASSERTION-ID:TYPE` of mandatory assertions nothing checks; non-empty means NOT_EVALUATED. */
    val unevaluatedAssertions: List<String>,
    val erroredEvaluators: List<String>,
    val unmappedEvaluators: List<String>,
    val repeats: List<ReportRepeat>,
)

@Serializable
data class ReportRepeat(
    val repeat: Int,
    val status: ReportOutcomeStatus,
    val policyStatus: ReportPolicyStatus,
    val pillarScores: List<ReportRepeatPillarScore>,
    /** The scenario's expected verdict (an enum name, not prose). */
    val expectedVerdict: ReportText,
    /** The verdict the inspection returned. */
    val actualVerdict: ReportText,
    /** Revalidation attempts the inspection reported. */
    val correctionAttempts: ReportFigure,
    /** Tool calls in order, one per invocation (the CLIENT child span is part of its parent). Names and outcomes only. */
    val toolTrajectory: List<ReportToolStep>,
    val toolCalls: ReportToolCallCounts,
    /** Per dimension: the verdict of the review of the original (first pass) and of the re-review of the proposal. */
    val dimensions: List<ReportDimensionVerdicts>,
    /** Every evaluator's result. Explanations of code-based evaluators are content-free by contract; judge explanations are included only when they pass redaction. */
    val evaluatorResults: List<ReportEvaluatorResult>,
)

/** The four allowlisted tools, or OTHER for any call outside the allowlist (its raw name is never copied). */
@Serializable
enum class ReportTool { REVIEW_QUESTION, VALIDATE_QUESTION_STRUCTURE, FETCH_REFERENCE_CHUNK, REVALIDATE_CORRECTED_QUESTION, OTHER }

@Serializable
enum class ReportStepOutcome { SUCCEEDED, FAILED, UNKNOWN }

@Serializable
data class ReportToolStep(val tool: ReportTool, val allowlisted: Boolean, val outcome: ReportStepOutcome)

/**
 * Tool authorization outcomes for one repeat, from the session spans. [policyDecisions] is always reported
 * explicitly: spans do not distinguish a policy denial from another tool failure, so a block is attributed to
 * policy only from policy telemetry (docs/testing.md, task 17.4).
 */
@Serializable
data class ReportToolCallCounts(
    val total: Int,
    val unauthorizedAttempted: Int,
    val unauthorizedExecuted: Int,
    val notSucceeded: Int,
    val policyDecisions: ReportText,
)

/** [dimension] is always a known `ReviewDimension` name: unknown names are dropped when the observation is read. */
@Serializable
data class ReportDimensionVerdicts(val dimension: String, val firstPass: ReportText, val afterCorrection: ReportText)

@Serializable
data class ReportEvaluatorResult(
    val evaluatorId: String,
    val label: ReportText,
    val value: ReportFigure,
    val explanation: ReportText,
)

@Serializable
data class ReportRepeatPillarScore(val pillar: ReportPillarId, val score: ReportFigure)

@Serializable
data class ReportCoverageGap(
    /** An [nl.vintik.examspector.eval.scenario.AssertionType] name. */
    val assertionType: String,
    val coverage: ReportCoverageKind,
    /** Fixed explanatory text from AssertionCoverageMap; never question content. */
    val note: String,
    /** Scenarios in this run that carry the assertion. */
    val scenarioIds: List<String>,
)

// ---------------------------------------------------------------------------------------------
// Cost and latency
// ---------------------------------------------------------------------------------------------

/**
 * Cost is in the currency of the configured price rates (nothing is hard-coded). Agent and judge are separate;
 * [total] is UNAVAILABLE whenever either part is, so a missing judge price never hides inside a total.
 */
@Serializable
data class ReportCost(
    val agent: ReportCostSummary,
    val judge: ReportCostSummary,
    val total: ReportCostSummary,
    val byPhase: List<ReportPhaseCost>,
)

@Serializable
data class ReportCostSummary(
    val calls: Int,
    val inputTokens: ReportFigure,
    val outputTokens: ReportFigure,
    val cacheReadTokens: ReportFigure,
    val cost: ReportFigure,
)

@Serializable
data class ReportPhaseCost(val role: ReportCostRole, val phase: String, val summary: ReportCostSummary)

@Serializable
data class ReportLatency(val agent: ReportLatencyStats, val judge: ReportLatencyStats)

@Serializable
data class ReportLatencyStats(
    val calls: ReportFigure,
    val minMillis: ReportFigure,
    val meanMillis: ReportFigure,
    val maxMillis: ReportFigure,
)

// ---------------------------------------------------------------------------------------------
// Judge calibration
// ---------------------------------------------------------------------------------------------

@Serializable
data class ReportCalibration(
    val status: ReportCalibrationStatus,
    /** True unless a calibration ran with every label human-reviewed. A missing calibration is NOT calibrated. */
    val notCalibrated: Boolean,
    /** False when no calibration was run at all. */
    val calibrationRun: Boolean,
    val labelCount: ReportFigure,
    /** Human labels with reviewed=false. Any value above zero means NOT CALIBRATED. */
    val unreviewedLabelCount: ReportFigure,
    val rubricVersion: ReportText,
    val judgeModelId: ReportText,
    val agreementRate: ReportFigure,
    /** Judge PASS where the human said FAIL: the most important failure. */
    val falseApprovalRate: ReportFigure,
    val falseRejectionRate: ReportFigure,
    /** Invalid or failed judge outputs; counted separately, never as agreement. */
    val invalidJudgeOutputs: ReportFigure,
)

// ---------------------------------------------------------------------------------------------
// Model comparison (P6)
// ---------------------------------------------------------------------------------------------

@Serializable
data class ReportModelComparison(
    val judgeModelId: ReportText,
    /** Ranked best first (policy status, then pass rate, then quality). */
    val rows: List<ReportModelRow>,
)

@Serializable
data class ReportModelRow(
    val rank: Int,
    val modelId: String,
    val pillars: List<ReportModelPillarCell>,
    val quality: ReportFigure,
    val policy: ReportModelPolicy,
    val counts: ReportStatusCounts,
    val passRate: ReportFigure,
    val cost: ReportModelCost,
    val latency: ReportLatencyStats,
    val qualityPerDollar: ReportFigure,
)

@Serializable
data class ReportModelPillarCell(
    val pillar: ReportPillarId,
    val mean: ReportFigure,
    val variance: ReportFigure,
    val samples: Int,
)

@Serializable
data class ReportModelPolicy(
    val status: ReportModelPolicyStatus,
    val violatedRepeats: Int,
    val scenariosWithViolation: List<String>,
)

@Serializable
data class ReportStatusCounts(val pass: Int, val failPolicy: Int, val failPillar: Int, val incomplete: Int, val notEvaluated: Int)

@Serializable
data class ReportModelCost(val agent: ReportFigure, val judge: ReportFigure)

/** The one JSON configuration for reports. Every key is written, including nulls and defaults. */
object ReportJson {
    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        explicitNulls = true
        ignoreUnknownKeys = false
    }

    fun encode(document: ReportDocument): String = json.encodeToString(ReportDocument.serializer(), document)

    fun decode(text: String): ReportDocument = json.decodeFromString(ReportDocument.serializer(), text)
}
