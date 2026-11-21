package nl.vintik.examspector.infra.aws.agentorchestrator

import aws.sdk.kotlin.services.bedrockagentcore.BedrockAgentCoreClient
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlockDelta
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlockDeltaEvent
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlockStart
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlockStartEvent
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessMessageStopEvent
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessStopReason
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessToolResultBlockStart
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessToolUseBlockStart
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessToolUseStatus
import aws.sdk.kotlin.services.bedrockagentcore.model.InvokeHarnessStreamOutput
import io.mockk.mockk
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.Tag
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.VerdictOutcome
import nl.vintik.examspector.agent.application.port.AgentPort
import nl.vintik.examspector.agent.application.port.AgentRequest
import nl.vintik.examspector.agent.application.port.AgentSession
import nl.vintik.examspector.agent.application.port.AgentTranscript
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.InspectionSnapshot
import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.application.port.RepairStorePort
import nl.vintik.examspector.agent.application.port.StoredInspection
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.InspectionReport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Feature: investigative-review-and-repair, Property 19: Stream errors and limit stops produce FAILED.
 *
 * For any event sequence containing an error (an exception while the stream is collected), an unknown
 * variant, or a limit stop reason (max_iterations_exceeded, max_output_tokens_exceeded, timeout_exceeded),
 * the real `HarnessAgentAdapter` folds it into a failed transcript and the real `InspectionRunner` records
 * FAILED and computes no verdict: no report or verdict is ever stored.
 *
 * No AWS, no model: canned SDK events through the real adapter and runner, fake store.
 *
 * **Validates: Requirements 9.2**
 */
@Tag("Property 19")
class StreamFailureProperty {

    private val id = InspectionId("0123456789abcdef0123456789abcdef0123456789abcdef")

    private sealed interface Trigger {
        data class LimitStop(val reason: String) : Trigger
        data object UnknownVariant : Trigger
        data object StreamError : Trigger
    }

    private sealed interface Benign {
        data class Text(val text: String) : Benign
        data class Tool(val selector: String, val isError: Boolean) : Benign
        data class Stop(val reason: String) : Benign
    }

    data class Scenario(
        val prefix: List<Any>,
        val trigger: Any,
        val suffix: List<Any>,
    )

    @Provide
    fun benign(): Arbitrary<Any> = Arbitraries.oneOf(
        Arbitraries.strings().ofMaxLength(20).map<Any> { Benign.Text(it) },
        Combinators.combine(
            Arbitraries.of(
                "review-question___review_question",
                "validate-question-structure___validate_question_structure",
                "fetch-reference-chunk___fetch_reference_chunk",
            ),
            Arbitraries.of(true, false),
        ).`as` { s, e -> Benign.Tool(s, e) as Any },
        Arbitraries.of("end_turn", "tool_use", "stop_sequence").map<Any> { Benign.Stop(it) },
    )

    @Provide
    fun trigger(): Arbitrary<Any> = Arbitraries.oneOf(
        Arbitraries.of("max_iterations_exceeded", "max_output_tokens_exceeded", "timeout_exceeded")
            .map<Any> { Trigger.LimitStop(it) },
        Arbitraries.just<Any>(Trigger.UnknownVariant),
        Arbitraries.just<Any>(Trigger.StreamError),
    )

    @Provide
    fun scenarios(): Arbitrary<Scenario> = Combinators.combine(
        benign().list().ofMaxSize(6),
        trigger(),
        benign().list().ofMaxSize(6),
    ).`as` { prefix, trigger, suffix -> Scenario(prefix, trigger, suffix) }

    @Property(tries = 200)
    fun `any error, unknown variant or limit stop records FAILED and computes no verdict`(
        @ForAll("scenarios") scenario: Scenario,
    ) {
        val adapter = HarnessAgentAdapter(
            client = mockk<BedrockAgentCoreClient>(relaxed = true),
            config = HarnessConfig("arn:harness", "ep", 5, 100, 60),
        )
        val trigger = scenario.trigger as Trigger
        val stream = flow {
            var counter = 0
            fun events(items: List<Any>): List<InvokeHarnessStreamOutput> =
                items.flatMap { toEvents(it as Benign, counter++) }
            events(scenario.prefix).forEach { emit(it) }
            when (trigger) {
                is Trigger.LimitStop -> emit(stop(trigger.reason))
                Trigger.UnknownVariant -> emit(InvokeHarnessStreamOutput.SdkUnknown)
                Trigger.StreamError -> throw IllegalStateException("stream broke")
            }
            events(scenario.suffix).forEach { emit(it) }
        }

        val store = RecordingStore()
        val agent = object : AgentPort {
            override suspend fun run(session: AgentSession, request: AgentRequest): AgentTranscript =
                adapter.consume(stream)
        }
        val runner = InspectionRunner(
            store,
            agent,
            AgentRequestBuilder(HarnessConfig("arn:harness", "ep", 5, 100, 60)),
            SessionIdGenerator(),
        ) { true }

        val outcome = runBlocking { runner.run(id) }

        assertEquals(RunOutcome.FAILED, outcome)
        assertNotNull(store.failedWith)
        assertNull(store.completed)
        assertNull(store.completedReport)
        assertTrue(store.events.contains("fail"))
        assertTrue(!store.events.contains("complete"))
    }

    private fun stop(reason: String): InvokeHarnessStreamOutput =
        InvokeHarnessStreamOutput.MessageStop(HarnessMessageStopEvent { stopReason = HarnessStopReason.fromValue(reason) })

    private fun toEvents(item: Benign, n: Int): List<InvokeHarnessStreamOutput> = when (item) {
        is Benign.Text -> listOf(
            InvokeHarnessStreamOutput.ContentBlockDelta(
                HarnessContentBlockDeltaEvent {
                    contentBlockIndex = n * 2
                    delta = HarnessContentBlockDelta.Text(item.text)
                },
            ),
        )
        is Benign.Tool -> listOf(
            InvokeHarnessStreamOutput.ContentBlockStart(
                HarnessContentBlockStartEvent {
                    contentBlockIndex = n * 2
                    start = HarnessContentBlockStart.ToolUse(
                        HarnessToolUseBlockStart { toolUseId = "u$n"; name = item.selector },
                    )
                },
            ),
            InvokeHarnessStreamOutput.ContentBlockStart(
                HarnessContentBlockStartEvent {
                    contentBlockIndex = n * 2 + 1
                    start = HarnessContentBlockStart.ToolResult(
                        HarnessToolResultBlockStart {
                            toolUseId = "u$n"
                            status = HarnessToolUseStatus.fromValue(if (item.isError) "error" else "success")
                        },
                    )
                },
            ),
        )
        is Benign.Stop -> listOf(stop(item.reason))
    }

    private class RecordingStore : RepairStorePort {
        private val question = inspectionJson.decodeFromString<InspectionRequest>(
            """{"stem":"S","format":"SINGLE_ANSWER",
               "options":[{"id":"a","text":"A","isCorrect":true},{"id":"b","text":"B","isCorrect":false}]}""",
        ).let { (InspectionRequestValidator.validate(it) as InspectionValidation.Valid).question }

        val events = mutableListOf<String>()
        var completed: VerdictOutcome? = null
        var completedReport: InspectionReport? = null
        var failedWith: FailureReason? = null

        override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) = error("not expected")
        override suspend fun snapshot(inspectionId: InspectionId): InspectionSnapshot? = null
        override suspend fun load(inspectionId: InspectionId) = StoredInspection(
            Inspection(inspectionId, question.copy(examContext = null), question.examContext),
            listOf(ChunkId("c-1")),
        )
        override suspend fun markRunning(inspectionId: InspectionId) { events += "running" }
        override suspend fun complete(inspectionId: InspectionId, outcome: VerdictOutcome) {
            events += "complete"
            completed = outcome
        }
        override suspend fun complete(inspectionId: InspectionId, report: InspectionReport) {
            events += "complete"
            completedReport = report
            completed = VerdictOutcome(report.verdict, report.unresolvedFindings)
        }
        override suspend fun fail(inspectionId: InspectionId, reason: FailureReason) {
            events += "fail"
            failedWith = reason
        }
    }
}
