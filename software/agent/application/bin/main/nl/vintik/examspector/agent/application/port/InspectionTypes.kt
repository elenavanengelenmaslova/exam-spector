package nl.vintik.examspector.agent.application.port

import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.ObservedRun
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.agent.application.decision.ToolResult
import nl.vintik.examspector.agent.application.decision.VerdictOutcome
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.EvidenceCitation
import nl.vintik.examspector.agent.domain.model.InspectionReport
import nl.vintik.examspector.agent.domain.model.ProposalId
import nl.vintik.examspector.agent.domain.model.QuestionChange
import nl.vintik.examspector.domain.model.ExamContext
import nl.vintik.examspector.domain.model.QuestionUnderReview

/** Server-generated, unguessable inspection identifier. */
@JvmInline
value class InspectionId(val value: String) {
    init { require(value.isNotBlank()) { "InspectionId must not be blank" } }
}

enum class InspectionStatus { ACCEPTED, RUNNING, COMPLETED, FAILED }

/** One inspection: the immutable original question, optional context, and its status. */
data class Inspection(
    val id: InspectionId,
    val question: QuestionUnderReview,
    val examContext: ExamContext? = null,
    val status: InspectionStatus = InspectionStatus.ACCEPTED,
)

/** An [Inspection] as stored, with the chunk ids that make up its authorized scope (ids only, never text). */
data class StoredInspection(val inspection: Inspection, val chunkIds: List<ChunkId>)

/**
 * What `GET /v1/inspections/{id}` can show: the status, plus the computed [outcome] once the inspection
 * completed, or the fixed content-free [failureReason] once it failed. Never carries question content.
 */
data class InspectionSnapshot(
    val status: InspectionStatus,
    val outcome: VerdictOutcome? = null,
    val failureReason: FailureReason? = null,
    val report: InspectionReport? = null,
    /** Opaque server-generated runtime session id, set when the harness run starts. Absent on older records. */
    val sessionId: String? = null,
    /** Observed harness stop reason, set once the run ended. Absent on older records. */
    val stopReason: StopReason? = null,
)

/** One caller-supplied unit of reference material. Its text is untrusted data. */
data class ReferenceChunk(
    val chunkId: ChunkId,
    val text: String,
    val source: String? = null,
)

/** Approval created by a separately authenticated caller, bound to exactly one proposal. */
data class ApprovalRecord(val inspectionId: InspectionId, val proposalId: ProposalId)

/** Server-generated identifiers for one agent run. Never caller-supplied. */
data class AgentSession(val inspectionId: InspectionId, val runtimeSessionId: String) {
    init {
        require(runtimeSessionId.length >= MIN_SESSION_ID_LENGTH) { "runtimeSessionId too short" }
    }

    companion object { const val MIN_SESSION_ID_LENGTH = 33 }
}

/** What the runner sends the agent: the question and context as structured data, never as system prompt. */
data class AgentRequest(
    val inspectionId: InspectionId,
    val question: QuestionUnderReview,
    val examContext: ExamContext? = null,
    val chunkIds: List<ChunkId> = emptyList(),
)

/** Why the agent run stopped. */
enum class StopReason { END_TURN, MAX_ITERATIONS, MAX_TOKENS, TIMEOUT, ERROR }

/** One tool call observed in the stream, with its observed result. Content-free. */
data class ToolCallRecord(val tool: ToolName, val result: ToolResult)

/**
 * The agent's own arguments of one `revalidate_corrected_question` call, read from the observed call
 * input. **Untrusted**: they only feed `ReportAssembler`, which bounds them, strips citations the
 * `EvidenceLedger` cannot back, and never lets them influence a verdict. Any part that does not decode is
 * empty (fail-safe).
 *
 * @property proposedExamContext the exam context the proposal carries; null when absent or undecodable
 */
data class AgentRevalidateArguments(
    val changes: List<QuestionChange> = emptyList(),
    val citations: List<EvidenceCitation> = emptyList(),
    val agentFindings: List<String> = emptyList(),
    val proposedExamContext: ExamContext? = null,
)

/**
 * The runner's record of what it observed: ordered tool calls and the stop reason, plus the typed
 * [observedRun] and the agent's [revalidateArguments] (one per observed revalidate call, in call order)
 * that `ReportAssembler` consumes. Neither carries assistant prose.
 */
data class AgentTranscript(
    val toolCalls: List<ToolCallRecord>,
    val stopReason: StopReason,
    val failure: FailureReason? = null,
    val observedRun: ObservedRun = ObservedRun(emptyList()),
    val revalidateArguments: List<AgentRevalidateArguments> = emptyList(),
) {
    fun toolResults(): List<ToolResult> = toolCalls.map { it.result }
}
