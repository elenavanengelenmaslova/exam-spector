package nl.vintik.examspector.agent.application.port

import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.VerdictOutcome
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.InspectionReport
import nl.vintik.examspector.domain.model.QuestionUnderReview

/** Chunk lookup and inspection creation; one exact-key read, no enumeration. */
interface ReferenceChunkPort {
    suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>)

    /** Null for both a missing and an out-of-scope chunk; callers cannot tell them apart. */
    suspend fun chunk(inspectionId: InspectionId, chunkId: ChunkId): ReferenceChunk?
}

/**
 * Read-only access to the immutable original question of one inspection, for the tools that review it.
 * One exact-key read, no enumeration, no write. The agent passes only the inspection id, so it can never
 * substitute an edited copy for the original (F-006, F-007).
 */
interface OriginalQuestionPort {
    /** The stored original with its exam context attached, or null when the inspection does not exist. */
    suspend fun original(inspectionId: InspectionId): QuestionUnderReview?
}

/** Inspection persistence: only `META` and `CHUNK#` items, every one expiring. */
interface RepairStorePort {
    /** Create-once: writes META conditionally, then the chunks. Fails if the inspection already exists. */
    suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>)


    /** Status plus, once finished, the outcome or failure reason. Null when the inspection does not exist. */
    suspend fun snapshot(inspectionId: InspectionId): InspectionSnapshot?

    /** The stored inspection and its authorized chunk ids, or null when it does not exist (or has expired). */
    suspend fun load(inspectionId: InspectionId): StoredInspection?

    /** Moves an existing inspection to `RUNNING`. Never creates an inspection. */
    suspend fun markRunning(inspectionId: InspectionId)

    suspend fun complete(inspectionId: InspectionId, outcome: VerdictOutcome)

    /** Records the opaque runtime session id on the mutable inspection record. Default no-op for older implementations. */
    suspend fun recordSession(inspectionId: InspectionId, sessionId: String) = Unit

    /** Records the observed harness stop reason on the mutable inspection record. Default no-op. */
    suspend fun recordStopReason(inspectionId: InspectionId, stopReason: StopReason) = Unit

    /**
     * Completes with the full report. Adapters override this to persist the whole report; the default keeps
     * the verdict and unresolved findings only, so older implementations still compile.
     */
    suspend fun complete(inspectionId: InspectionId, report: InspectionReport) =
        complete(inspectionId, VerdictOutcome(report.verdict, report.unresolvedFindings))

    suspend fun fail(inspectionId: InspectionId, reason: FailureReason)
}

/** Approval lookup. Reads only; the agent has no way to create approvals. */

/** Runs the managed agent and returns what the runner observed. */
interface AgentPort {
    suspend fun run(session: AgentSession, request: AgentRequest): AgentTranscript
}
