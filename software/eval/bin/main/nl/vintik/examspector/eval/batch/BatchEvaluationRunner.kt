package nl.vintik.examspector.eval.batch

import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.cost.CostRole
import nl.vintik.examspector.eval.cost.Phase
import nl.vintik.examspector.eval.cost.UsageRecord

/** How a batch job ended. Only [CLEAN] is usable as a result; everything else is reported, never passed. */
enum class BatchOutcome {
    /** COMPLETED, every submitted session scored, no failed session, no failed evaluator. */
    CLEAN,

    /** Finished, but not everything was scored: COMPLETED_WITH_ERRORS, or a coverage / failure-count mismatch. */
    PARTIAL,
    FAILED,
    STOPPED,
    START_FAILED,
    STATUS_FAILED,
    TIMED_OUT,
}

data class BatchPollPolicy(val maxAttempts: Int = 120, val intervalMillis: Long = 30_000) {
    init {
        require(maxAttempts >= 1) { "maxAttempts must be at least 1" }
        require(intervalMillis >= 0) { "intervalMillis must not be negative" }
    }
}

/** Result of one batch job. [snapshot] is the last status read, if any. */
data class BatchRunResult(
    val spec: BatchJobSpec,
    val handle: BatchHandle?,
    val snapshot: BatchSnapshot?,
    val outcome: BatchOutcome,
    val polls: Int,
) {
    val clean: Boolean get() = outcome == BatchOutcome.CLEAN
}

/**
 * Starts one batch job, polls it (bounded) to a terminal state and classifies the result. It makes no
 * pass/fail claim about the agent: it only says whether the evaluation itself is complete enough to
 * be trusted. Content-free: nothing is logged or stored.
 *
 * Cost: the batch API reports no token usage in `GetBatchEvaluation`, so one JUDGE record with
 * unreported usage is recorded per finished job. The ledger then reports the figure as unavailable
 * instead of guessing, and the number of judge jobs stays visible.
 */
class BatchEvaluationRunner(
    private val port: BatchEvaluationPort,
    private val policy: BatchPollPolicy = BatchPollPolicy(),
    private val ledger: CostLedger? = null,
    private val delayMillis: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
) {
    suspend fun run(spec: BatchJobSpec): BatchRunResult {
        val handle = runCatching { port.start(spec) }.getOrElse {
            return BatchRunResult(spec, null, null, BatchOutcome.START_FAILED, 0)
        }
        var snapshot: BatchSnapshot? = null
        var polls = 0
        while (polls < policy.maxAttempts) {
            polls++
            val current = runCatching { port.get(handle) }.getOrElse {
                return BatchRunResult(spec, handle, snapshot, BatchOutcome.STATUS_FAILED, polls)
            }
            snapshot = current
            if (current.status.isTerminal) break
            if (polls < policy.maxAttempts) delayMillis(policy.intervalMillis)
        }
        val last = checkNotNull(snapshot) { "at least one poll always runs" }
        if (!last.status.isTerminal) return BatchRunResult(spec, handle, last, BatchOutcome.TIMED_OUT, polls)
        ledger?.record(UsageRecord(CostRole.JUDGE, Phase(COST_PHASE), usage = null))
        return BatchRunResult(spec, handle, last, classify(spec, last), polls)
    }

    private fun classify(spec: BatchJobSpec, snapshot: BatchSnapshot): BatchOutcome = when (snapshot.status) {
        BatchStatus.FAILED -> BatchOutcome.FAILED
        BatchStatus.STOPPED -> BatchOutcome.STOPPED
        BatchStatus.COMPLETED_WITH_ERRORS -> BatchOutcome.PARTIAL
        BatchStatus.COMPLETED -> if (isComplete(spec, snapshot)) BatchOutcome.CLEAN else BatchOutcome.PARTIAL
        else -> error("classify is only called for terminal statuses")
    }

    private fun isComplete(spec: BatchJobSpec, snapshot: BatchSnapshot): Boolean {
        val counts = snapshot.counts ?: return false
        val expected = spec.sessions.size
        return counts.completed == expected && counts.failed == 0 && counts.ignored == 0 && counts.inProgress == 0 &&
            snapshot.summaries.isNotEmpty() && snapshot.summaries.none { it.totalFailed > 0 } &&
            spec.evaluatorIds.all { id -> snapshot.summaries.any { it.evaluatorId == id } }
    }

    companion object {
        const val COST_PHASE = "batch-evaluation"
    }
}

/** One evaluator (or evaluator dimension) compared across two batch runs. */
data class BatchScoreDelta(
    val evaluatorId: String,
    val dimension: String?,
    val baseline: Double?,
    val treatment: Double?,
    /** treatment - baseline; null unless both runs are clean and both averages exist. */
    val delta: Double?,
)

/**
 * Before/after (or model A / model B) comparison of two batch runs over the same scenarios (pillar P6).
 * A delta is produced only when both runs are [BatchOutcome.CLEAN]; otherwise the averages stay visible
 * but no delta is claimed.
 */
object BatchComparison {
    fun compare(baseline: BatchRunResult, treatment: BatchRunResult): List<BatchScoreDelta> {
        val comparable = baseline.clean && treatment.clean
        val base = averages(baseline)
        val treat = averages(treatment)
        return (base.keys + treat.keys).sortedWith(compareBy({ it.first }, { it.second.orEmpty() })).map { key ->
            val b = base[key]
            val t = treat[key]
            BatchScoreDelta(key.first, key.second, b, t, if (comparable && b != null && t != null) t - b else null)
        }
    }

    private fun averages(run: BatchRunResult): Map<Pair<String, String?>, Double> =
        run.snapshot?.summaries.orEmpty()
            .mapNotNull { s -> s.averageScore?.let { (s.evaluatorId to s.dimension) to it } }
            .toMap()
}
