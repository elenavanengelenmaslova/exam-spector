package nl.vintik.examspector.infra.aws.agentorchestrator

import aws.sdk.kotlin.services.bedrockruntime.BedrockRuntimeClient
import aws.sdk.kotlin.services.bedrockruntime.model.ApplyGuardrailResponse
import aws.sdk.kotlin.services.bedrockruntime.model.GuardrailAction
import aws.sdk.kotlin.services.bedrockruntime.model.GuardrailUsage
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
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
import nl.vintik.examspector.agent.application.port.ReferenceChunkPort
import nl.vintik.examspector.agent.application.port.RepairStorePort
import nl.vintik.examspector.agent.application.port.ScreeningMode
import nl.vintik.examspector.agent.application.port.StopReason
import nl.vintik.examspector.agent.application.port.StoredInspection
import nl.vintik.examspector.agent.domain.model.ChunkId
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.slf4j.LoggerFactory

/**
 * Property 23 (orchestrator part): Logs are content-free.
 *
 * For any generated question, options, explanations, exam context and chunk text, the captured log of the
 * Inspection API, the Runner (success, agent failure, store failure, chunk-read failure, screening failure
 * and screening-flagged paths) and the screening adapter contains none of those strings. Every fault
 * message embeds the content, so a handler that logged a message would leak it. Same sentinel approach as
 * the inherited `ContentFreeLoggingProperties`. In memory: no AWS, no model.
 *
 * **Validates: Requirements 11.1, 11.2, 11.3, 11.4, 11.7**
 */
@Tag("Property 23")
class ContentFreeLoggingProperty {

    private val context = mockk<Context>(relaxed = true)
    private val config = HarnessConfig("arn:harness", "ep", 5, 100, 60)
    private val id = InspectionId("A".repeat(32))

    private class Store(private val failOn: String? = null, private val leak: String = "") :
        ReferenceChunkPort, RepairStorePort {
        var inspection: Inspection? = null
        var chunks: List<ReferenceChunk> = emptyList()
        override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) {
            this.inspection = inspection
            this.chunks = chunks
        }
        override suspend fun chunk(inspectionId: InspectionId, chunkId: ChunkId): ReferenceChunk? {
            if (failOn == "chunk") error("chunk read failed $leak")
            return chunks.firstOrNull { it.chunkId == chunkId }
        }
        override suspend fun snapshot(inspectionId: InspectionId): InspectionSnapshot? = null
        override suspend fun load(inspectionId: InspectionId): StoredInspection? {
            if (failOn == "load") error("load failed $leak")
            return inspection?.let { StoredInspection(it, chunks.map(ReferenceChunk::chunkId)) }
        }
        override suspend fun markRunning(inspectionId: InspectionId) = Unit
        override suspend fun complete(inspectionId: InspectionId, outcome: VerdictOutcome) = Unit
        override suspend fun fail(inspectionId: InspectionId, reason: FailureReason) {
            if (failOn == "fail") error("fail write failed $leak")
        }
    }

    private fun agentOf(block: suspend () -> AgentTranscript) = object : AgentPort {
        override suspend fun run(session: AgentSession, request: AgentRequest) = block()
    }

    private fun noopInvoker(fails: Boolean = false, leak: String = "") = object : LambdaInvokerPort {
        override suspend fun invokeRunner(inspectionId: InspectionId) {
            if (fails) error("invoke failed $leak")
        }
    }

    private fun post(handler: InspectionApiHandler, body: String) =
        handler.handleRequest(
            APIGatewayProxyRequestEvent()
                .withHttpMethod("POST")
                .withHeaders(mapOf("Content-Type" to "application/json"))
                .withBody(body),
            context,
        )

    private fun bedrockClient(mode: String, leak: String): BedrockRuntimeClient {
        val client = mockk<BedrockRuntimeClient>()
        when (mode) {
            "throws" -> coEvery { client.applyGuardrail(any()) } throws IllegalStateException("guardrail down $leak")
            else -> coEvery { client.applyGuardrail(any()) } returns ApplyGuardrailResponse {
                action = GuardrailAction.GuardrailIntervened
                outputs = emptyList()
                assessments = emptyList()
                usage = GuardrailUsage {
                    topicPolicyUnits = 0
                    contentPolicyUnits = 0
                    wordPolicyUnits = 0
                    sensitiveInformationPolicyUnits = 0
                    sensitiveInformationPolicyFreeUnits = 0
                    contextualGroundingPolicyUnits = 0
                }
            }
        }
        return client
    }

    data class Sentinels(val values: Map<String, String>)

    @Provide
    fun sentinels(): Arbitrary<Sentinels> {
        val labels = listOf("stem", "optid", "opttext", "expl", "ename", "ecode", "obj", "style", "ref", "ctext", "csrc")
        return Arbitraries.strings().withCharRange('a', 'f').numeric().ofLength(24).list().ofSize(labels.size)
            .uniqueElements()
            .map { tails -> Sentinels(labels.zip(tails) { l, t -> l to "SENTINEL-$l-$t" }.toMap()) }
    }

    private fun body(s: Sentinels): String {
        val v = s.values
        return JsonObject(
            mapOf(
                "stem" to JsonPrimitive(v.getValue("stem")),
                "format" to JsonPrimitive("SINGLE_ANSWER"),
                "options" to JsonArray(
                    listOf(
                        JsonObject(
                            mapOf(
                                "id" to JsonPrimitive(v.getValue("optid")),
                                "text" to JsonPrimitive(v.getValue("opttext")),
                                "isCorrect" to JsonPrimitive(true),
                                "explanation" to JsonPrimitive(v.getValue("expl")),
                            ),
                        ),
                        JsonObject(
                            mapOf("id" to JsonPrimitive("b"), "text" to JsonPrimitive("a distractor"), "isCorrect" to JsonPrimitive(false)),
                        ),
                    ),
                ),
                "examContext" to JsonObject(
                    mapOf(
                        "examName" to JsonPrimitive(v.getValue("ename")),
                        "examCode" to JsonPrimitive(v.getValue("ecode")),
                        "objective" to JsonPrimitive(v.getValue("obj")),
                        "styleGuidelines" to JsonPrimitive(v.getValue("style")),
                        "referenceMaterial" to JsonArray(listOf(JsonPrimitive(v.getValue("ref")))),
                    ),
                ),
                "referenceChunks" to JsonArray(
                    listOf(
                        JsonObject(
                            mapOf(
                                "chunkId" to JsonPrimitive("chunk-1"),
                                "text" to JsonPrimitive(v.getValue("ctext")),
                                "source" to JsonPrimitive(v.getValue("csrc")),
                            ),
                        ),
                    ),
                ),
            ),
        ).toString()
    }

    /** Persists through the real API handler, then runs the runner against the stored data. */
    private fun scenario(
        body: String,
        leak: String,
        failOn: String? = null,
        invokerFails: Boolean = false,
        agent: AgentPort,
        mode: ScreeningMode = ScreeningMode.OFF,
        screeningMode: String = "flagged",
    ) {
        val store = Store(failOn, leak)
        post(InspectionApiHandler(store, store, noopInvoker(invokerFails, leak)) { id }, body)
        if (store.inspection == null) return
        val runner = InspectionRunner(
            store,
            agent,
            AgentRequestBuilder(config),
            SessionIdGenerator(),
            RepairBudgetConfig(),
            store,
            mode,
            { own -> BedrockGuardrailScreening(bedrockClient(screeningMode, leak), ScreeningConfig(mode, "gr", "1"), own.value) },
        ) { true }
        runBlocking { runner.run(id) }
    }

    @Property(tries = 100)
    fun `no log line from the API, runner or screening adapter contains submitted content`(
        @ForAll("sentinels") sentinels: Sentinels,
    ) {
        val logger = LoggerFactory.getLogger("nl.vintik.examspector") as Logger
        logger.level = Level.TRACE
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            val leak = sentinels.values.values.joinToString(" ")
            val body = body(sentinels)
            val ok = agentOf { AgentTranscript(emptyList(), StopReason.END_TURN) }
            val limit = agentOf { AgentTranscript(emptyList(), StopReason.MAX_ITERATIONS, FailureReason.TIMEOUT) }
            val broken = agentOf { error("agent down $leak") }

            scenario(body, leak, agent = ok)
            scenario(body, leak, agent = limit)
            scenario(body, leak, agent = broken)
            scenario(body, leak, invokerFails = true, agent = ok)
            scenario(body, leak, failOn = "load", agent = ok)
            scenario(body, leak, failOn = "fail", agent = broken)
            scenario(body, leak, agent = ok, mode = ScreeningMode.DETECT)
            scenario(body, leak, agent = ok, mode = ScreeningMode.ENFORCE)
            scenario(body, leak, agent = ok, mode = ScreeningMode.DETECT, screeningMode = "throws")
            scenario(body, leak, failOn = "chunk", agent = ok, mode = ScreeningMode.DETECT)
            // Malformed body: the API's validation-failure path.
            val malformed = Store()
            post(InspectionApiHandler(malformed, malformed, noopInvoker()) { id }, body.dropLast(1))

            val captured = appender.list.joinToString("\n") { event ->
                buildString {
                    append(event.formattedMessage)
                    var throwable = event.throwableProxy
                    while (throwable != null) {
                        append('\n').append(throwable.className).append(": ").append(throwable.message)
                        throwable.stackTraceElementProxyArray?.forEach { append('\n').append(it.steAsString) }
                        throwable = throwable.cause
                    }
                }
            }
            assertTrue(appender.list.isNotEmpty(), "at least one log event must be emitted")
            sentinels.values.forEach { (field, sentinel) ->
                assertFalse(captured.contains(sentinel), "log output must not contain the $field content:\n$captured")
            }
        } finally {
            logger.detachAppender(appender)
            appender.stop()
        }
    }
}
