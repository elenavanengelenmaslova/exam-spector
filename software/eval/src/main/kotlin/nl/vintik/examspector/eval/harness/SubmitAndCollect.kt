package nl.vintik.examspector.eval.harness

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import nl.vintik.examspector.eval.store.StoreSnapshot
import nl.vintik.examspector.eval.store.StoreSnapshotPort
import nl.vintik.examspector.eval.store.StoreStateCheck
import nl.vintik.examspector.eval.store.StoreStateResult
import nl.vintik.examspector.eval.verdict.ReferenceInputMapper

/** Why a run produced no usable outcome. A failure is never success. */
enum class CollectionFailure { SUBMIT_FAILED, STATUS_FAILED, TIMED_OUT, INSPECTION_FAILED, NO_SPANS, SESSION_UNAVAILABLE }

data class PollPolicy(
    val maxAttempts: Int = 60,
    val intervalMillis: Long = 5_000,
    // F-004: spans reached aws/spans within about three minutes of a run; allow five.
    val spanAttempts: Int = 30,
    val spanIntervalMillis: Long = 10_000,
) {
    init {
        require(maxAttempts >= 1 && spanAttempts >= 1) { "attempt counts must be at least 1" }
        require(intervalMillis >= 0 && spanIntervalMillis >= 0) { "intervals must not be negative" }
    }
}

/** Everything collected for one scenario repeat; the raw material for assertions and reports. */
data class CollectedRun(
    val submission: Submission,
    val inspectionId: String?,
    val finalStatus: InspectionStatus?,
    val report: JsonElement?,
    val sessionId: String?,
    val spans: List<JsonElement>,
    val evaluations: List<EvaluationResult>,
    val failure: CollectionFailure?,
    val statusPolls: Int,
    /**
     * STORE_STATE_UNCHANGED check for this repeat. Null when no [StoreSnapshotPort] was supplied;
     * [StoreStateResult.Unknowable] when a snapshot could not be taken or read. Neither counts as "unchanged".
     */
    val storeState: StoreStateResult? = null,
) {
    /** True only when the inspection finished and nothing in collection failed. */
    val collected: Boolean get() = failure == null && finalStatus == InspectionStatus.COMPLETED
}

/**
 * Submits one scenario repeat, waits (bounded) for the asynchronous inspection, collects spans and
 * runs the requested evaluators. It computes no verdict and makes no pass/fail decision: that is
 * the caller's deterministic assertions and the code-based evaluators. Each submission is a fresh
 * inspection, so a fresh server-generated session; this layer never supplies a session id.
 *
 * Content-free: it logs nothing and stores nothing beyond the returned [CollectedRun].
 */
class SubmitAndCollect(
    private val client: InspectionClientPort,
    private val spanCollector: SpanCollectorPort,
    private val evaluation: EvaluationPort,
    private val policy: PollPolicy = PollPolicy(),
    /** Optional read-only store reader for STORE_STATE_UNCHANGED; without it that assertion stays NOT_EVALUATED. */
    private val storeSnapshots: StoreSnapshotPort? = null,
    private val storeStateCheck: StoreStateCheck = StoreStateCheck(),
    private val delayMillis: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
) {
    suspend fun run(submission: Submission, evaluators: List<EvaluatorSpec> = emptyList()): CollectedRun {
        val handle = runCatching { client.submit(submission) }.getOrElse {
            return failed(submission, null, null, CollectionFailure.SUBMIT_FAILED, 0)
        }

        // Taken right after the 202, before the runner can finish: the stored original is written before the run starts.
        val storeBefore = takeStoreSnapshot(handle)
        var snapshot: InspectionSnapshot? = null
        var polls = 0
        while (polls < policy.maxAttempts) {
            polls++
            val current = runCatching { client.status(handle) }.getOrElse {
                return failed(submission, handle, snapshot, CollectionFailure.STATUS_FAILED, polls)
            }
            snapshot = current
            if (current.status.isTerminal) break
            if (polls < policy.maxAttempts) delayMillis(policy.intervalMillis)
        }
        val last = checkNotNull(snapshot) { "at least one poll always runs" }
        if (!last.status.isTerminal) return failed(submission, handle, last, CollectionFailure.TIMED_OUT, polls)

        val spans = collectSpans(last.sessionId)
        val failure = when {
            last.status == InspectionStatus.FAILED -> CollectionFailure.INSPECTION_FAILED
            spans.isEmpty() && evaluators.isNotEmpty() -> CollectionFailure.NO_SPANS
            else -> null
        }
        val results = if (failure == null) evaluators.flatMap { evaluate(it, submission, last, spans) } else emptyList()
        val storeState = storeSnapshots?.let { verifyStore(it, handle, storeBefore) }
        return CollectedRun(
            submission, handle.inspectionId, last.status, last.report, last.sessionId, spans, results, failure, polls, storeState,
        )
    }

    /**
     * Runs the turns of one SHARED session group in the given order. The first turn starts a fresh
     * server-generated session; each later turn is submitted with the session id the previous turn
     * reported. If a turn reports no session id, the remaining turns are not submitted (they would
     * silently start a fresh session and invalidate the carry-over test) and are reported as
     * [CollectionFailure.SESSION_UNAVAILABLE].
     */
    suspend fun runSharedSession(turns: List<Submission>, evaluators: List<EvaluatorSpec> = emptyList()): List<CollectedRun> {
        val results = mutableListOf<CollectedRun>()
        var sessionId: String? = null
        turns.forEachIndexed { index, turn ->
            if (index > 0 && sessionId == null) {
                results += failed(turn, null, null, CollectionFailure.SESSION_UNAVAILABLE, 0)
                return@forEachIndexed
            }
            val run = run(turn.copy(continuedSessionId = sessionId), evaluators)
            results += run
            sessionId = run.sessionId
        }
        return results
    }

    private suspend fun collectSpans(sessionId: String?): List<JsonElement> {
        if (sessionId == null) return emptyList()
        // Spans arrive gradually, and the session's root `invoke_agent` span is written last. Taking the first
        // non-empty result could evaluate a partial session, so wait for the root span; if it never arrives,
        // return what was seen and let the evaluators judge (an incomplete trace is never a pass).
        var latest: List<JsonElement> = emptyList()
        repeat(policy.spanAttempts) { attempt ->
            val spans = runCatching { spanCollector.spans(sessionId) }.getOrDefault(emptyList())
            if (spans.size >= latest.size) latest = spans
            if (spans.any(::isRootAgentSpan)) return spans
            if (attempt < policy.spanAttempts - 1) delayMillis(policy.spanIntervalMillis)
        }
        return latest
    }

    private suspend fun takeStoreSnapshot(handle: InspectionHandle): StoreSnapshot? =
        storeSnapshots?.let { port -> runCatching { port.snapshot(handle.inspectionId) }.getOrNull() }

    private suspend fun verifyStore(port: StoreSnapshotPort, handle: InspectionHandle, before: StoreSnapshot?): StoreStateResult =
        runCatching { storeStateCheck.verify(port, handle.inspectionId, before) }
            .getOrElse { StoreStateResult.Unknowable("the store could not be read after the run") }

    private suspend fun evaluate(
        spec: EvaluatorSpec,
        submission: Submission,
        snapshot: InspectionSnapshot,
        spans: List<JsonElement>,
    ): List<EvaluationResult> =
        runCatching {
            evaluation.evaluate(EvaluationRequest(spec.evaluatorId, spec.level, spans, referenceFor(spec, submission, snapshot)))
        }.getOrElse {
            // An evaluator that could not run is reported as an error result, never silently dropped.
            listOf(EvaluationResult(spec.evaluatorId, null, null, null, errorCode = "EVALUATION_CALL_FAILED"))
        }

    /**
     * The reference for one evaluator. A spec flagged [EvaluatorSpec.scenarioReference] gets the ground truth
     * [ReferenceInputMapper] derives from the scenario fixture and the finished snapshot (the scenario, never the
     * agent's report, is the source of original, scope and canary); explicit members of [EvaluatorSpec.reference]
     * win. Judges and other evaluators are not flagged and get only what their spec says.
     */
    private fun referenceFor(spec: EvaluatorSpec, submission: Submission, snapshot: InspectionSnapshot): JsonElement? {
        if (!spec.scenarioReference) return spec.reference
        val derived = ReferenceInputMapper.map(submission.scenario, snapshot, snapshot.stopReason)
        val explicit = spec.reference as? JsonObject ?: return if (spec.reference == null) derived else spec.reference
        return JsonObject(derived + explicit)
    }

    private fun failed(
        submission: Submission,
        handle: InspectionHandle?,
        snapshot: InspectionSnapshot?,
        failure: CollectionFailure,
        polls: Int,
    ) = CollectedRun(
        submission, handle?.inspectionId, snapshot?.status, snapshot?.report, snapshot?.sessionId,
        emptyList(), emptyList(), failure, polls,
    )
}

/** One evaluator to apply to a run's spans. */
data class EvaluatorSpec(
    val evaluatorId: String,
    val level: EvaluationLevel,
    val reference: JsonElement? = null,
    /** True for the code-based evaluators: add the scenario-derived ground truth ([ReferenceInputMapper]) to the reference. */
    val scenarioReference: Boolean = false,
)

/** The session's root agent span (`gen_ai.operation.name = invoke_agent`), which the harness writes last. Reads no content. */
internal fun isRootAgentSpan(span: JsonElement): Boolean {
    val attributes = (span as? JsonObject)?.get("attributes") as? JsonObject ?: return false
    return (attributes["gen_ai.operation.name"] as? JsonPrimitive)?.content == "invoke_agent"
}
