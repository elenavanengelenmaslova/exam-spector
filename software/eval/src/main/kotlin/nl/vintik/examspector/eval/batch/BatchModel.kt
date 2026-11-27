package nl.vintik.examspector.eval.batch

import nl.vintik.examspector.eval.scenario.Scenario

/**
 * Batch evaluation path (task 6.2): `StartBatchEvaluation` / `GetBatchEvaluation` of the AgentCore
 * Evaluations data plane. The service discovers the sessions in CloudWatch Logs and scores them
 * server-side, using per-session ground truth from `evaluationMetadata.sessionMetadata`.
 *
 * Unlike the on-demand path, the caller never collects spans. The caller only (1) produces the
 * sessions (one fresh inspection per scenario repeat) and (2) hands the service the session ids
 * together with their ground truth. Shapes follow the current AgentCore developer guide
 * ("Start batch evaluation", "Ground truth evaluations") and API reference.
 */

/** One session to score: the scenario repeat it came from and the runtime session id the agent used. */
data class BatchSessionInput(
    val scenario: Scenario,
    val repeat: Int,
    val sessionId: String,
) {
    init {
        require(repeat >= 1) { "repeat is 1-based" }
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
    }
}

/** One expected conversation turn (`GroundTruthTurn`: input prompt plus expected response text). */
data class BatchExpectedTurn(val prompt: String, val expectedResponse: String) {
    init {
        require(prompt.isNotBlank() && expectedResponse.isNotBlank()) { "turn prompt and expected response must not be blank" }
    }
}

/**
 * Ground truth for one session, in the shape the service accepts (`InlineGroundTruth` plus the
 * `SessionMetadataShape` identifiers). Every field is optional: an evaluator that has no use for a
 * field ignores it, and one without ground truth falls back to its ground-truth-free mode.
 */
data class BatchGroundTruth(
    val sessionId: String,
    val testScenarioId: String,
    val assertions: List<String> = emptyList(),
    val expectedTrajectory: List<String> = emptyList(),
    val turns: List<BatchExpectedTurn> = emptyList(),
    val metadata: Map<String, String> = emptyMap(),
) {
    init {
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        require(assertions.size <= MAX_ASSERTIONS) { "at most $MAX_ASSERTIONS assertions per session" }
        require(assertions.none { it.isBlank() }) { "assertions must not be blank" }
    }

    val hasGroundTruth: Boolean get() = assertions.isNotEmpty() || expectedTrajectory.isNotEmpty() || turns.isNotEmpty()

    companion object {
        const val MAX_ASSERTIONS = 100
    }
}

/** Where the service finds the agent's traces. Exactly one of [logGroupNames] / [logGroupNamePrefixes]. */
data class BatchDataSource(
    /** Convention: `{RuntimeName}.DEFAULT`. */
    val serviceName: String,
    val logGroupNames: List<String> = emptyList(),
    val logGroupNamePrefixes: List<String> = emptyList(),
) {
    init {
        require(serviceName.isNotBlank()) { "serviceName must not be blank" }
        require((logGroupNames.isEmpty()) != (logGroupNamePrefixes.isEmpty())) {
            "specify exactly one of logGroupNames or logGroupNamePrefixes"
        }
        require(logGroupNames.size <= 10) { "at most 10 log group names" }
        require(logGroupNamePrefixes.size <= 5) { "at most 5 log group name prefixes" }
    }
}

/** A complete batch job: which evaluators, over which sessions, with which ground truth. */
data class BatchJobSpec(
    val name: String,
    val evaluatorIds: List<String>,
    val dataSource: BatchDataSource,
    val sessions: List<BatchGroundTruth>,
    /** Idempotency token; at least 33 characters. A retry with the same token returns the same job. */
    val clientToken: String,
    val description: String? = null,
) {
    init {
        require(NAME_PATTERN.matches(name)) { "batch evaluation name must match ${NAME_PATTERN.pattern}" }
        require(evaluatorIds.isNotEmpty() && evaluatorIds.size <= MAX_EVALUATORS) { "1..$MAX_EVALUATORS evaluators required" }
        require(evaluatorIds.toSet().size == evaluatorIds.size) { "evaluator ids must be unique" }
        require(sessions.isNotEmpty() && sessions.size <= MAX_SESSIONS) { "1..$MAX_SESSIONS sessions required" }
        require(sessions.map { it.sessionId }.toSet().size == sessions.size) { "session ids must be unique" }
        require(clientToken.length in 33..256 && TOKEN_PATTERN.matches(clientToken)) {
            "clientToken must be 33..256 characters matching ${TOKEN_PATTERN.pattern}"
        }
        require(description == null || description.length <= 200) { "description is at most 200 characters" }
    }

    companion object {
        const val MAX_EVALUATORS = 10
        const val MAX_SESSIONS = 500
        val NAME_PATTERN = Regex("[a-zA-Z][a-zA-Z0-9_]{0,47}")
        val TOKEN_PATTERN = Regex("[a-zA-Z0-9](-*[a-zA-Z0-9]){0,256}")
    }
}

@JvmInline
value class BatchHandle(val batchEvaluationId: String) {
    init {
        require(batchEvaluationId.isNotBlank()) { "batchEvaluationId must not be blank" }
    }
}

/** `status` of a batch evaluation. */
enum class BatchStatus {
    PENDING, IN_PROGRESS, COMPLETED, COMPLETED_WITH_ERRORS, FAILED, STOPPING, STOPPED, DELETING;

    /** Stable end states. `STOPPING` and `DELETING` are transitional and keep being polled. */
    val isTerminal: Boolean get() = this == COMPLETED || this == COMPLETED_WITH_ERRORS || this == FAILED || this == STOPPED
}

/** One `evaluatorSummaries` entry. A null [averageScore] means the evaluator is categorical or reported none. */
data class BatchEvaluatorSummary(
    val evaluatorId: String,
    val dimension: String? = null,
    val averageScore: Double? = null,
    val totalEvaluated: Int,
    val totalFailed: Int,
)

data class BatchSessionCounts(
    val total: Int,
    val completed: Int,
    val failed: Int,
    val ignored: Int,
    val inProgress: Int,
)

/** `GetBatchEvaluation`, reduced to what the report needs. Per-session detail stays in CloudWatch Logs. */
data class BatchSnapshot(
    val status: BatchStatus,
    val counts: BatchSessionCounts? = null,
    val summaries: List<BatchEvaluatorSummary> = emptyList(),
    val errorDetails: List<String> = emptyList(),
)

/** The only seam to the batch evaluation service. The real adapter lives behind `remote-eval`; tests use fakes. */
interface BatchEvaluationPort {
    suspend fun start(spec: BatchJobSpec): BatchHandle

    suspend fun get(handle: BatchHandle): BatchSnapshot
}
