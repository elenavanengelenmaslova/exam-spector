package nl.vintik.examspector.infra.aws.agentorchestrator

import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlockDelta
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlockStart
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessToolResultBlockDelta
import aws.sdk.kotlin.services.bedrockagentcore.model.InvokeHarnessStreamOutput
import aws.smithy.kotlin.runtime.content.Document
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.ObservedCall
import nl.vintik.examspector.agent.application.decision.ObservedRun
import nl.vintik.examspector.agent.application.decision.ObservedToolBody
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.agent.application.decision.ToolPayload
import nl.vintik.examspector.agent.application.decision.ToolResult
import nl.vintik.examspector.agent.application.port.AgentRevalidateArguments
import nl.vintik.examspector.agent.application.port.AgentTranscript
import nl.vintik.examspector.agent.application.port.StopReason
import nl.vintik.examspector.agent.application.port.ToolCallRecord
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.EvidenceCitation
import nl.vintik.examspector.agent.domain.model.Finding
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.QuestionChange
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralIssue
import nl.vintik.examspector.agent.domain.model.StructuralIssueCode
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.ExamContext
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.rule.StructuralViolation

/** What the reducer tells the adapter besides the transcript. */
internal sealed interface ReducerSignal {
    /** An observed `revalidate_corrected_question` call went past the repair budget; stop collecting (Req 5.5). */
    data object BudgetExceeded : ReducerSignal
}

/**
 * Folds the `InvokeHarness` event stream into an [AgentTranscript] and an [ObservedRun] (Req 5.3, 5.5,
 * 9.4, 12.1, 10.8, 10.9).
 *
 * It records only what the runner can observe: tool names, call order, success or error status, the
 * fetched chunk id, the decoded typed tool-result bodies, and stop reasons. Assistant text, reasoning and
 * metadata deltas are discarded, so nothing the agent says can become an input to the verdict (Req 5.2).
 * Not thread-safe; one instance per run.
 *
 * Assumption (to be verified on first deploy; see `docs/architecture.md`, "Tool-result bodies in the
 * InvokeHarness stream"): a Gateway tool result body is carried in `toolResult` content-block deltas as
 * `json` or `text` pieces. They are buffered per `toolUseId` and decoded after the stream, per tool, into
 * mirror DTOs of the tool outputs (the orchestrator does not depend on `agent-tools`). A body that is
 * missing, oversized, mistyped or inconsistent is absent, never guessed; the call still counts, but it
 * cannot supply a review outcome or a proposal.
 *
 * Mapping:
 * - `toolUse` start opens a pending call. The Gateway selector is `<target>___<tool>`; the part after
 *   the last `___` is matched to a [ToolName]. A name that matches none fails the run as denied.
 * - `toolResult` start closes the call by `toolUseId`; a result for a call never seen fails the run.
 *   `status = error` becomes [ToolResult.Failed] (`INTERNAL`) with no body. Otherwise the body is the
 *   tool's envelope (`{"status":"SUCCEEDED","data":...}` or `{"status":"FAILED","reason":...}`): only a
 *   `SUCCEEDED` envelope whose `data` decodes is a [ToolResult.Succeeded]; `FAILED` maps its reason, and a
 *   missing, unknown or malformed envelope is a failure, never a success. Calls are recorded in result
 *   order. The first revalidate call beyond [maxAttempts] is still recorded and reported as
 *   [ReducerSignal.BudgetExceeded].
 * - `messageStop.stopReason`: limit stops and other abnormal reasons set a failure.
 * - an unknown event variant sets a failure; see [streamFailed] for stream exceptions.
 */
internal class HarnessStreamReducer(private val maxAttempts: Int = RepairBudgetConfig.DEFAULT_MAX_ATTEMPTS) {
    private class PendingCall(val name: String) {
        val input = StringBuilder()
    }

    /** One closed call: its tool, status, call input, and the body pieces buffered after its result start. */
    private class ClosedCall(val tool: ToolName, val isError: Boolean, val input: String) {
        val pieces = mutableListOf<Piece>()
        var size = 0
        var overflow = false

        /** Decided once, after the stream: both the result and the body derive from this one evaluation. */
        var evaluation: Evaluation? = null
    }

    /**
     * What one closed call amounts to once its envelope is read. Success needs a decoded body; every
     * other outcome is a failure, so an unreadable result can never be counted as a success.
     */
    private sealed interface Evaluation {
        data class Succeeded(val body: ObservedToolBody) : Evaluation
        data class Failed(val reason: FailureReason) : Evaluation
    }

    private sealed interface Piece {
        data class Text(val value: String) : Piece
        data class Structured(val value: JsonElement) : Piece
    }

    private val pending = LinkedHashMap<String, PendingCall>()
    private val toolBlockToCall = HashMap<Int, String>()
    private val resultBlockToCall = HashMap<Int, ClosedCall>()
    private val closed = mutableListOf<ClosedCall>()
    private var revalidateCalls = 0
    private var failure: FailureReason? = null
    private var worstStop: StopReason = StopReason.END_TURN

    fun accept(event: InvokeHarnessStreamOutput): ReducerSignal? = when (event) {
        is InvokeHarnessStreamOutput.ContentBlockStart -> onStart(event.value.contentBlockIndex, event.value.start)
        is InvokeHarnessStreamOutput.ContentBlockDelta -> {
            onDelta(event.value.contentBlockIndex, event.value.delta)
            null
        }
        is InvokeHarnessStreamOutput.MessageStop -> {
            onStop(event.value.stopReason.value)
            null
        }
        is InvokeHarnessStreamOutput.SdkUnknown -> {
            fail(StopReason.ERROR, FailureReason.INTERNAL)
            null
        }
        else -> null // messageStart, contentBlockStop, metadata and hookEvent carry no verdict input
    }

    /**
     * Records a stream-level error. The Kotlin SDK models `validationException`, `internalServerException`
     * and `runtimeClientError` stream events as exceptions thrown while the flow is collected, not as
     * union variants, so the adapter reports them here (Req 10.8).
     */
    fun streamFailed() = fail(StopReason.ERROR, FailureReason.INTERNAL)

    fun transcript(): AgentTranscript {
        val stop = if (failure != null) worstStop else StopReason.END_TURN
        return AgentTranscript(
            toolCalls = closed.map { ToolCallRecord(it.tool, resultOf(it)) },
            stopReason = stop,
            failure = failure,
            observedRun = observedRun(),
            revalidateArguments = revalidateArguments(),
        )
    }

    /** The typed run for `ReportAssembler`: one [ObservedCall] per closed call, in result order. */
    fun observedRun(): ObservedRun = ObservedRun(closed.map { ObservedCall(resultOf(it), bodyOf(it)) })

    /** The agent's arguments, one entry per observed revalidate call in call order (Req 3.4, 4.4). */
    fun revalidateArguments(): List<AgentRevalidateArguments> =
        closed.filter { it.tool == ToolName.REVALIDATE_CORRECTED_QUESTION }.map { argumentsOf(it.input) }

    private fun onStart(index: Int, start: HarnessContentBlockStart?): ReducerSignal? {
        val toolUse = (start as? HarnessContentBlockStart.ToolUse)?.value
        if (toolUse != null) {
            pending[toolUse.toolUseId] = PendingCall(toolUse.name)
            toolBlockToCall[index] = toolUse.toolUseId
            return null
        }
        val result = (start as? HarnessContentBlockStart.ToolResult)?.value ?: return null
        val call = pending.remove(result.toolUseId)
        if (call == null) {
            // A result for a call we never saw cannot be attributed to a tool: fail rather than guess.
            fail(StopReason.ERROR, FailureReason.INTERNAL)
            return null
        }
        val tool = toolNameOf(call.name)
        if (tool == null) {
            fail(StopReason.ERROR, FailureReason.DENIED)
            return null
        }
        val closedCall = ClosedCall(tool, result.status?.value == STATUS_ERROR, call.input.toString())
        closed += closedCall
        resultBlockToCall[index] = closedCall
        if (tool != ToolName.REVALIDATE_CORRECTED_QUESTION) return null
        revalidateCalls++
        return if (revalidateCalls > maxAttempts) ReducerSignal.BudgetExceeded else null
    }

    private fun onDelta(index: Int, delta: HarnessContentBlockDelta?) {
        when (delta) {
            is HarnessContentBlockDelta.ToolUse ->
                toolBlockToCall[index]?.let { pending[it]?.input?.append(delta.value.input) }
            is HarnessContentBlockDelta.ToolResult -> resultBlockToCall[index]?.let { buffer(it, delta.value) }
            else -> Unit // text, reasoningContent and toolResultMetadata are never recorded
        }
    }

    private fun buffer(call: ClosedCall, deltas: List<HarnessToolResultBlockDelta>) {
        deltas.forEach { piece ->
            val parsed = when (piece) {
                is HarnessToolResultBlockDelta.Text -> Piece.Text(piece.value)
                is HarnessToolResultBlockDelta.Json -> piece.value.toJsonElement()?.let { Piece.Structured(it) }
                else -> null
            }
            call.size += when (parsed) {
                is Piece.Text -> parsed.value.length
                is Piece.Structured -> parsed.value.toString().length
                null -> 0
            }
            if (parsed == null || call.size > MAX_BODY_CHARS) call.overflow = true else call.pieces += parsed
        }
    }

    private fun onStop(reason: String) {
        when (reason) {
            "max_iterations_exceeded" -> fail(StopReason.MAX_ITERATIONS, FailureReason.INTERNAL)
            "max_output_tokens_exceeded", "max_tokens" -> fail(StopReason.MAX_TOKENS, FailureReason.INTERNAL)
            "timeout_exceeded" -> fail(StopReason.TIMEOUT, FailureReason.TIMEOUT)
            "content_filtered", "malformed_model_output", "malformed_tool_use", "interrupted",
            "model_context_window_exceeded", "hook_stopped",
            -> fail(StopReason.ERROR, FailureReason.INTERNAL)
            else -> Unit // end_turn, tool_use, tool_result, stop_sequence, partial_turn
        }
    }

    /** The first failure wins; later ones never overwrite the recorded reason. */
    private fun fail(stop: StopReason, reason: FailureReason) {
        if (failure == null) {
            failure = reason
            worstStop = stop
        }
    }

    private fun toolNameOf(name: String): ToolName? {
        val bare = name.substringAfterLast(SELECTOR_SEPARATOR)
        return ToolName.entries.firstOrNull { it.name.equals(bare, ignoreCase = true) }
    }

    /** Success only when the envelope said `SUCCEEDED` and its body decoded; everything else is a failure. */
    private fun resultOf(call: ClosedCall): ToolResult = when (val evaluation = evaluationOf(call)) {
        is Evaluation.Failed -> ToolResult.Failed(call.tool, evaluation.reason)
        is Evaluation.Succeeded -> ToolResult.Succeeded(call.tool, payloadOf(evaluation.body))
    }

    /**
     * Only `fetch_reference_chunk` carries a structured payload, and only from a decoded body whose chunk id
     * is the requested one (see [decodeChunk]); a failed or undecodable fetch never reaches the evidence ledger.
     */
    private fun payloadOf(body: ObservedToolBody): ToolPayload =
        (body as? ObservedToolBody.Chunk)?.let { ToolPayload.ReferenceChunkFetched(it.chunkId) } ?: ToolPayload.Opaque

    private fun requestedChunkId(rawInput: String): String? =
        parseObject(rawInput)?.get("chunkId")?.stringOrNull()?.takeIf { it.isNotBlank() }

    // ---- body decoding (fail-safe: anything undecodable is absent) -------------------------------

    private fun bodyOf(call: ClosedCall): ObservedToolBody? = (evaluationOf(call) as? Evaluation.Succeeded)?.body

    private fun evaluationOf(call: ClosedCall): Evaluation =
        call.evaluation ?: evaluate(call).also { call.evaluation = it }

    /**
     * Reads the tool's own envelope (`{"status":"SUCCEEDED","data":{...}}` or
     * `{"status":"FAILED","reason":"..."}`, see `ToolHandler.encode`). The MCP-level status only says the
     * Gateway delivered a response; the envelope says whether the tool succeeded. A missing, unknown or
     * malformed status, a missing or undecodable `data`, and an oversized or absent result are all
     * failures. An unknown failure reason maps to [FailureReason.INTERNAL].
     */
    private fun evaluate(call: ClosedCall): Evaluation {
        if (call.isError || call.overflow) return Evaluation.Failed(FailureReason.INTERNAL)
        val envelope = resultElement(call.pieces) as? JsonObject ?: return Evaluation.Failed(FailureReason.INTERNAL)
        return when ((envelope["status"] as? JsonPrimitive)?.takeIf { it.isString }?.content) {
            STATUS_SUCCEEDED -> {
                val data = envelope["data"] as? JsonObject
                val body = data?.let { runCatching { decodeBody(call, it) }.getOrNull() }
                if (body == null) Evaluation.Failed(FailureReason.INTERNAL) else Evaluation.Succeeded(body)
            }
            STATUS_FAILED -> Evaluation.Failed(failureReasonOf(envelope["reason"]))
            else -> Evaluation.Failed(FailureReason.INTERNAL)
        }
    }

    private fun failureReasonOf(reason: JsonElement?): FailureReason {
        val name = (reason as? JsonPrimitive)?.takeIf { it.isString }?.content
        return FailureReason.entries.firstOrNull { it.name == name } ?: FailureReason.INTERNAL
    }

    private fun decodeBody(call: ClosedCall, data: JsonElement): ObservedToolBody? = when (call.tool) {
        ToolName.REVIEW_QUESTION -> decodeReview(data)
        ToolName.VALIDATE_QUESTION_STRUCTURE -> decodeStructure(data)
        ToolName.FETCH_REFERENCE_CHUNK -> decodeChunk(data, call.input)
        ToolName.REVALIDATE_CORRECTED_QUESTION -> decodeRevalidation(data)
    }

    /** One structured piece, or all text pieces joined and parsed; a mix or several structured pieces is absent. */
    private fun resultElement(pieces: List<Piece>): JsonElement? {
        val structured = pieces.filterIsInstance<Piece.Structured>()
        val texts = pieces.filterIsInstance<Piece.Text>()
        val raw = when {
            structured.size == 1 && texts.isEmpty() -> structured.single().value
            structured.isEmpty() && texts.isNotEmpty() ->
                runCatching { json.parseToJsonElement(texts.joinToString("") { it.value }) }.getOrNull()
            else -> null
        }
        return raw?.let(::unwrapMcp)
    }

    /**
     * A Gateway MCP result may wrap the tool's JSON as `{"content":[{"type":"text","text":"{...}"}]}`;
     * unwrap one level. Anything else is used as is.
     */
    private fun unwrapMcp(element: JsonElement): JsonElement? {
        val content = (element as? JsonObject)?.get("content") as? JsonArray ?: return element
        val text = (content.singleOrNull() as? JsonObject)?.get("text")?.stringOrNull() ?: return null
        return runCatching { json.parseToJsonElement(text) }.getOrNull()
    }

    private fun decodeReview(element: JsonElement): ObservedToolBody.Review? {
        val out = json.decodeFromJsonElement(ReviewOut.serializer(), element)
        val outcome = when {
            out.reviewed && out.report != null && out.violations.isEmpty() -> ReviewOutcome.Reviewed(out.report)
            !out.reviewed && out.report == null && out.violations.isNotEmpty() ->
                ReviewOutcome.StructurallyRejected(out.violations.map { it.toViolation() })
            else -> return null
        }
        return ObservedToolBody.Review(out.digest, outcome)
    }

    private fun decodeStructure(element: JsonElement): ObservedToolBody.Structure? {
        val out = json.decodeFromJsonElement(StructureOut.serializer(), element)
        if (out.valid != out.violations.isEmpty()) return null
        val outcome = if (out.valid) {
            StructuralOutcome.Valid
        } else {
            StructuralOutcome.Invalid(
                out.violations.map { StructuralIssue(StructuralIssueCode.valueOf(it.code), it.message) },
            )
        }
        return ObservedToolBody.Structure(out.digest, outcome)
    }

    /** Only the id is kept, and only when it is the chunk the agent asked for; text never enters the run. */
    private fun decodeChunk(element: JsonElement, rawInput: String): ObservedToolBody.Chunk? {
        val out = json.decodeFromJsonElement(ChunkOut.serializer(), element)
        val requested = requestedChunkId(rawInput)
        return if (out.chunkId.isNotBlank() && out.chunkId == requested) {
            ObservedToolBody.Chunk(ChunkId(out.chunkId))
        } else {
            null
        }
    }

    private fun decodeRevalidation(element: JsonElement): ObservedToolBody.Revalidation {
        val out = json.decodeFromJsonElement(RevalidationOut.serializer(), element)
        return ObservedToolBody.Revalidation(out.proposal, out.revalidation)
    }

    // ---- agent arguments (untrusted, per-field fail-safe) ----------------------------------------

    private fun argumentsOf(rawInput: String): AgentRevalidateArguments {
        val args = parseObject(rawInput) ?: return AgentRevalidateArguments()
        return AgentRevalidateArguments(
            changes = decodeList(args["changes"], QuestionChange.serializer()),
            citations = decodeList(args["citations"], EvidenceCitation.serializer()),
            agentFindings = decodeList(args["agentFindings"], Finding.serializer()).map { it.finding },
            proposedExamContext = args["examContext"]?.let {
                runCatching { json.decodeFromJsonElement(ExamContext.serializer(), it) }.getOrNull()
            },
        )
    }

    private fun <T> decodeList(element: JsonElement?, serializer: KSerializer<T>): List<T> {
        if (element == null) return emptyList()
        return runCatching { json.decodeFromJsonElement(ListSerializer(serializer), element) }
            .getOrDefault(emptyList())
    }

    private fun parseObject(raw: String): JsonObject? =
        runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()

    private fun JsonElement.stringOrNull(): String? =
        (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun Document.toJsonElement(): JsonElement? = when (this) {
        is Document.Map -> JsonObject(value.mapValues { (_, v) -> v?.toJsonElement() ?: JsonNull })
        is Document.List -> JsonArray(value.map { it?.toJsonElement() ?: JsonNull })
        is Document.String -> JsonPrimitive(value)
        is Document.Boolean -> JsonPrimitive(value)
        is Document.Number -> JsonPrimitive(value)
        else -> null
    }

    // Mirrors of the tool output DTOs in agent-tools (this module must not depend on it). Closed fields only.

    @Serializable
    private data class ViolationOut(val code: String, val message: String) {
        fun toViolation() = StructuralViolation(StructuralViolation.Code.valueOf(code), message)
    }

    @Serializable
    private data class ReviewOut(
        val reviewed: Boolean,
        val digest: QuestionDigest,
        val report: ReviewReport? = null,
        val violations: List<ViolationOut> = emptyList(),
    )

    @Serializable
    private data class StructureOut(
        val valid: Boolean,
        val violations: List<ViolationOut>,
        val digest: QuestionDigest,
    )

    /** The text field is deliberately not mirrored: chunk text never enters the run. */
    @Serializable
    private data class ChunkOut(val chunkId: String)

    @Serializable
    private data class RevalidationOut(val proposal: ProposedQuestion, val revalidation: RevalidationResult)

    companion object {
        private const val SELECTOR_SEPARATOR = "___"
        private const val STATUS_ERROR = "error"
        private const val STATUS_SUCCEEDED = "SUCCEEDED"
        private const val STATUS_FAILED = "FAILED"

        /** Upper bound on one buffered tool-result body; larger is treated as absent. */
        internal const val MAX_BODY_CHARS = 1_000_000

        private val json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }
    }
}
