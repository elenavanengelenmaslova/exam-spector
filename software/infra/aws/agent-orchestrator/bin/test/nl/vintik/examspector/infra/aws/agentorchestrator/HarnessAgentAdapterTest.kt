package nl.vintik.examspector.infra.aws.agentorchestrator

import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlockDelta
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlockDeltaEvent
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlockStart
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlockStartEvent
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessMessageStopEvent
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessStopReason
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessToolResultBlockDelta
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessToolResultBlockStart
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessToolUseStatus
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessToolUseBlockDelta
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessToolUseBlockStart
import aws.sdk.kotlin.services.bedrockagentcore.model.InvokeHarnessStreamOutput
import aws.sdk.kotlin.services.bedrockagentcore.model.RuntimeClientError
import aws.sdk.kotlin.services.bedrockagentcore.model.ValidationException
import aws.sdk.kotlin.services.bedrockagentcore.model.ValidationExceptionReason
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.slf4j.LoggerFactory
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

    private fun body(index: Int, text: String) = InspectionEvents.delta(
        index,
        HarnessContentBlockDelta.ToolResult(listOf(HarnessToolResultBlockDelta.Text(text))),
    )

    /** The tools' own wire format (`ToolHandler.encode`). */
    private fun succeeded(data: String) = """{"status":"SUCCEEDED","data":$data}"""

    private fun stop(reason: String): InvokeHarnessStreamOutput =
        InvokeHarnessStreamOutput.MessageStop(HarnessMessageStopEvent { stopReason = HarnessStopReason.fromValue(reason) })

    private suspend fun consume(vararg events: InvokeHarnessStreamOutput) =
        adapter.consume(flow { events.forEach { emit(it) } })

    @Test
    fun `tool calls are recorded in result order and gateway selectors are mapped to tool names`() = runTest {
        val t = consume(
            toolUse(0, "u1", "validate___validate_question_structure"),
            input(0, "{}"),
            result(1, "u1"),
            body(1, succeeded("""{"valid":true,"violations":[],"digest":"${"1".repeat(64)}"}""")),
            toolUse(2, "u2", "review___review_question"),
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
            toolUse(0, "u1", "fetch___fetch_reference_chunk"),
            input(0, "{\"inspectionId\":\"x\","),
            input(0, "\"chunkId\":\"c-9\"}"),
            result(1, "u1"),
            body(1, succeeded("""{"chunkId":"c-9","text":"t"}""")),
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

    private fun capturedLog(run: suspend () -> Unit): String {
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        root.level = Level.ALL
        root.addAppender(appender)
        try {
            kotlinx.coroutines.runBlocking { run() }
        } finally {
            root.detachAppender(appender)
        }
        return appender.list.joinToString("\n") { it.formattedMessage }
    }

    @Test
    fun `a runtime client error logs the bounded service message and none of the streamed content`() {
        val serviceText = "An error occurred (modelStreamErrorException) when calling the ConverseStream operation: " +
            "Model produced invalid sequence as part of ToolUse."
        // Question content reaches the stream as assistant text; none of it may be logged.
        val stream: Flow<InvokeHarnessStreamOutput> = flow {
            emit(
                InspectionEvents.delta(
                    0,
                    HarnessContentBlockDelta.Text("PLANTED-STEM-9f3a PLANTED-OPTION-77c1"),
                ),
            )
            throw RuntimeClientError { message = serviceText + "\n{\"x\":1}" + "z".repeat(1000) }
        }
        val log = capturedLog { adapter.consume(stream) }
        assertTrue(log.contains("modelStreamErrorException"), log)
        assertTrue(log.contains("invalid sequence as part of ToolUse"), log)
        assertFalse(log.contains("PLANTED"), log)
        assertFalse(log.contains("{") || log.contains("\""), log)
        assertTrue(log.length < 600, "message must be truncated")
    }

    @Test
    fun `a validation exception never has its message logged`() {
        val stream: Flow<InvokeHarnessStreamOutput> = flow {
            throw ValidationException { message = "bad value PLANTED-STEM-9f3a"; reason = ValidationExceptionReason.fromValue("FieldValidationFailed") }
        }
        val log = capturedLog { adapter.consume(stream) }
        assertTrue(log.contains("ValidationException"), log)
        assertFalse(log.contains("PLANTED"), log)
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
