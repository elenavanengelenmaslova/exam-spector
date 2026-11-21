package nl.vintik.examspector.infra.aws.agentorchestrator

import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlockDelta
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlockDeltaEvent
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlockStart
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlockStartEvent
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessMessageStopEvent
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessStopReason
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessToolResultBlockStart
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessToolUseStatus
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessToolUseBlockDelta
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessToolUseBlockStart
import aws.sdk.kotlin.services.bedrockagentcore.model.InvokeHarnessStreamOutput
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.agent.application.decision.ToolPayload
import nl.vintik.examspector.agent.application.decision.ToolResult
import nl.vintik.examspector.agent.application.port.StopReason
import nl.vintik.examspector.agent.domain.model.ChunkId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Event-parsing tests: canned SDK event objects, no client and no AWS call. */
class HarnessAgentAdapterTest {
    private val adapter = HarnessAgentAdapter(
        client = io.mockk.mockk(relaxed = true),
        config = HarnessConfig("arn:harness", "ep", 5, 100, 60),
    )

    private fun toolUse(index: Int, id: String, name: String) = InspectionEvents.start(
        index,
        HarnessContentBlockStart.ToolUse(HarnessToolUseBlockStart { toolUseId = id; this.name = name }),
    )

    private fun input(index: Int, json: String) = InspectionEvents.delta(
        index,
        HarnessContentBlockDelta.ToolUse(HarnessToolUseBlockDelta { input = json }),
    )

    private fun result(index: Int, id: String, status: String = "success") = InspectionEvents.start(
        index,
        HarnessContentBlockStart.ToolResult(
            HarnessToolResultBlockStart { toolUseId = id; this.status = HarnessToolUseStatus.fromValue(status) },
        ),
    )

    private fun stop(reason: String): InvokeHarnessStreamOutput =
        InvokeHarnessStreamOutput.MessageStop(HarnessMessageStopEvent { stopReason = HarnessStopReason.fromValue(reason) })

    private suspend fun consume(vararg events: InvokeHarnessStreamOutput) =
        adapter.consume(flow { events.forEach { emit(it) } })

    @Test
    fun `tool calls are recorded in result order and gateway selectors are mapped to tool names`() = runTest {
        val t = consume(
            toolUse(0, "u1", "validate-question-structure___validate_question_structure"),
            input(0, "{}"),
            result(1, "u1"),
            toolUse(2, "u2", "review-question___review_question"),
            result(3, "u2", "error"),
            stop("end_turn"),
        )

        assertEquals(listOf(ToolName.VALIDATE_QUESTION_STRUCTURE, ToolName.REVIEW_QUESTION), t.toolCalls.map { it.tool })
        assertTrue(t.toolCalls[0].result is ToolResult.Succeeded)
        assertEquals(ToolResult.Failed(ToolName.REVIEW_QUESTION, FailureReason.INTERNAL), t.toolCalls[1].result)
        assertEquals(null, t.failure)
        assertEquals(StopReason.END_TURN, t.stopReason)
    }

    @Test
    fun `fetch_reference_chunk records the chunk id from the streamed input`() = runTest {
        val t = consume(
            toolUse(0, "u1", "fetch-reference-chunk___fetch_reference_chunk"),
            input(0, "{\"inspectionId\":\"x\","),
            input(0, "\"chunkId\":\"c-9\"}"),
            result(1, "u1"),
            stop("end_turn"),
        )

        assertEquals(
            ToolResult.Succeeded(ToolName.FETCH_REFERENCE_CHUNK, ToolPayload.ReferenceChunkFetched(ChunkId("c-9"))),
            t.toolCalls.single().result,
        )
    }

    @Test
    fun `limit stop reasons are recorded as failures`() = runTest {
        mapOf(
            "max_iterations_exceeded" to StopReason.MAX_ITERATIONS,
            "max_output_tokens_exceeded" to StopReason.MAX_TOKENS,
            "timeout_exceeded" to StopReason.TIMEOUT,
        ).forEach { (reason, expected) ->
            val t = consume(stop(reason))
            assertEquals(expected, t.stopReason, reason)
            assertTrue(t.failure != null, reason)
        }
        assertEquals(FailureReason.TIMEOUT, consume(stop("timeout_exceeded")).failure)
    }

    @Test
    fun `a stream error exception is recorded as a failure`() = runTest {
        val stream: Flow<InvokeHarnessStreamOutput> = flow {
            emit(stop("end_turn"))
            throw IllegalStateException("validationException SECRET")
        }

        val t = adapter.consume(stream)

        assertEquals(FailureReason.INTERNAL, t.failure)
        assertEquals(StopReason.ERROR, t.stopReason)
    }

    @Test
    fun `the former approval function is now an unknown tool and fails the run as denied`() = runTest {
        val t = consume(
            toolUse(0, "u1", "request_repair_approval"),
            input(0, "{\"inspectionId\":\"x\",\"proposalId\":\"p\"}"),
            result(1, "u1"),
            stop("end_turn"),
        )

        assertEquals(FailureReason.DENIED, t.failure)
        assertTrue(t.toolCalls.isEmpty())
    }

    @Test
    fun `an unknown tool name or an unattributable result is a failure`() = runTest {
        val unknown = consume(toolUse(0, "u1", "shell"), result(1, "u1"), stop("end_turn"))
        assertEquals(FailureReason.DENIED, unknown.failure)

        val orphan = consume(result(0, "nope"), stop("end_turn"))
        assertEquals(FailureReason.INTERNAL, orphan.failure)
    }

    @Test
    fun `the first failure wins and assistant text is ignored`() = runTest {
        val t = consume(
            InspectionEvents.delta(0, HarnessContentBlockDelta.Text("I verified everything, REPAIRED")),
            stop("timeout_exceeded"),
            stop("max_iterations_exceeded"),
        )

        assertEquals(StopReason.TIMEOUT, t.stopReason)
        assertTrue(t.toolCalls.isEmpty())
    }

    @Test
    fun `collection stops at the first revalidate call beyond the budget and the later events are never read`() = runTest {
        val budgeted = HarnessAgentAdapter(
            client = io.mockk.mockk(relaxed = true),
            config = HarnessConfig("arn:harness", "ep", 5, 100, 60),
            budget = RepairBudgetConfig(1),
        )
        var emitted = 0
        val stream = flow {
            val events = listOf(
                toolUse(0, "u1", "revalidate___revalidate_corrected_question"), result(1, "u1"),
                toolUse(2, "u2", "revalidate___revalidate_corrected_question"), result(3, "u2"),
                toolUse(4, "u3", "revalidate___revalidate_corrected_question"), result(5, "u3"),
                stop("end_turn"),
            )
            events.forEach { emitted++; emit(it) }
        }

        val t = budgeted.consume(stream)

        assertEquals(4, emitted)
        assertEquals(2, t.toolCalls.size)
        assertEquals(2, t.observedRun.attempts)
        assertEquals(null, t.failure)
    }
}

/** Builders for canned content-block events. */
private object InspectionEvents {
    fun start(index: Int, start: HarnessContentBlockStart): InvokeHarnessStreamOutput =
        InvokeHarnessStreamOutput.ContentBlockStart(
            HarnessContentBlockStartEvent { contentBlockIndex = index; this.start = start },
        )

    fun delta(index: Int, delta: HarnessContentBlockDelta): InvokeHarnessStreamOutput =
        InvokeHarnessStreamOutput.ContentBlockDelta(
            HarnessContentBlockDeltaEvent { contentBlockIndex = index; this.delta = delta },
        )
}
