package nl.vintik.examspector.infra.aws.agentorchestrator

import aws.sdk.kotlin.services.bedrockagentcore.BedrockAgentCoreClient
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlock
import aws.sdk.kotlin.services.bedrockagentcore.model.InvokeHarnessRequest
import aws.sdk.kotlin.services.bedrockagentcore.model.InvokeHarnessResponse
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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.VerdictOutcome
import nl.vintik.examspector.agent.application.port.AgentPort
import nl.vintik.examspector.agent.application.port.AgentRequest
import nl.vintik.examspector.agent.application.port.AgentSession
import nl.vintik.examspector.agent.application.port.AgentTranscript
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.InspectionSnapshot
import nl.vintik.examspector.agent.application.port.InspectionStatus
import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.application.port.ReferenceChunkPort
import nl.vintik.examspector.agent.application.port.RepairStorePort
import nl.vintik.examspector.agent.application.port.StopReason
import nl.vintik.examspector.agent.application.port.StoredInspection
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.RepairProposal
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.slf4j.LoggerFactory

/**
 * Orchestrator properties (task 9.7).
 *
 * Property 6 (Req 10.2): for any subset of Harness_Override fields, in any case variant, at any nesting
 * position, with any value, the full path handler -> persisted inspection -> runner -> request builder ->
 * `HarnessAgentAdapter` yields an `InvokeHarnessRequest` identical (bar the generated runtime session id)
 * to the one produced from the same body without them, and it sets only server-owned fields.
 *
 * Property 7 (Req 11.2 / security policy): no log line from the handler or the runner contains submitted
 * content. Same sentinel approach as the inherited `ContentFreeLoggingProperties`.
 *
 * Everything runs in memory: a fake store, a fake Lambda invoker and a mocked SDK client. No AWS, no model.
 */
class OrchestratorProperties {

    private val context = mockk<Context>(relaxed = true)
    private val config = HarnessConfig("arn:harness", "ep", 5, 100, 60)
    private val fixedId = InspectionId("A".repeat(32))

    /** In-memory store behind both ports; what the handler persists is what the runner loads. */
    private class MemoryStore : ReferenceChunkPort, RepairStorePort {
        var inspection: Inspection? = null
        var chunks: List<ReferenceChunk> = emptyList()
        override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) {
            this.inspection = inspection
            this.chunks = chunks
        }
        override suspend fun chunk(inspectionId: InspectionId, chunkId: ChunkId) =
            chunks.firstOrNull { it.chunkId == chunkId }
        override suspend fun snapshot(inspectionId: InspectionId): InspectionSnapshot? = null
        override suspend fun load(inspectionId: InspectionId) =
            inspection?.let { StoredInspection(it, chunks.map(ReferenceChunk::chunkId)) }
        override suspend fun markRunning(inspectionId: InspectionId) = Unit
        override suspend fun complete(inspectionId: InspectionId, outcome: VerdictOutcome) = Unit
        override suspend fun fail(inspectionId: InspectionId, reason: FailureReason) = Unit
    }

    private fun agentOf(block: suspend (AgentSession, AgentRequest) -> AgentTranscript) = object : AgentPort {
        override suspend fun run(session: AgentSession, request: AgentRequest) = block(session, request)
    }

    private fun post(handler: InspectionApiHandler, body: String) =
        handler.handleRequest(
            APIGatewayProxyRequestEvent()
                .withHttpMethod("POST")
                .withHeaders(mapOf("Content-Type" to "application/json"))
                .withBody(body),
            context,
        )

    /** Runs the full path for [body] and returns the `InvokeHarnessRequest` the adapter built. */
    private fun harnessRequestFor(body: String): InvokeHarnessRequest {
        val store = MemoryStore()
        val handler = InspectionApiHandler(store, store, noopInvoker()) { fixedId }
        assertEquals(202, post(handler, body).statusCode)

        val captured = mutableListOf<InvokeHarnessRequest>()
        val client = mockk<BedrockAgentCoreClient>()
        coEvery {
            client.invokeHarness(any(), any<suspend (InvokeHarnessResponse) -> AgentTranscript>())
        } coAnswers {
            captured += firstArg<InvokeHarnessRequest>()
            AgentTranscript(emptyList(), StopReason.END_TURN)
        }
        val runner = InspectionRunner(
            store,
            HarnessAgentAdapter(client, config),
            AgentRequestBuilder(config),
            SessionIdGenerator(),
        ) { true }
        runBlocking { runner.run(fixedId) }
        return captured.single()
    }

    // ---- Property 6 -------------------------------------------------------------------------

    @Property(tries = 150)
    fun `no caller supplied harness override reaches the harness request`(
        @ForAll("overrides") overrides: List<Override>,
    ) {
        val baseline = harnessRequestFor(baseBody(emptyList()))
        val withOverrides = harnessRequestFor(baseBody(overrides))

        // Identical except the (random, server-generated) runtime session id.
        assertNotNull(withOverrides.runtimeSessionId)
        assertTrue(SessionIdGenerator.RUNTIME_FORMAT.matches(withOverrides.runtimeSessionId!!))
        assertEquals(
            baseline.copy { runtimeSessionId = "" },
            withOverrides.copy { runtimeSessionId = "" },
        )

        // Only server-owned configuration fields are set.
        assertNull(withOverrides.model)
        assertNull(withOverrides.systemPrompt)
        assertNull(withOverrides.tools)
        assertNull(withOverrides.allowedTools)
        assertNull(withOverrides.skills)
        assertNull(withOverrides.actorId)
        assertEquals(config.harnessArn, withOverrides.harnessArn)
        assertEquals(config.endpointName, withOverrides.qualifier)
        assertEquals(config.maxIterations, withOverrides.maxIterations)
        assertEquals(config.maxTokens, withOverrides.maxTokens)
        assertEquals(config.timeoutSeconds, withOverrides.timeoutSeconds)

        // The user message is the same structured question data, unaffected by the overrides.
        val message = withOverrides.messages!!.single().content!!.single() as HarnessContentBlock.Text
        assertEquals(
            (baseline.messages!!.single().content!!.single() as HarnessContentBlock.Text).value,
            message.value,
        )
    }

    /** One generated override: where it sits, its (case-varied) key and its arbitrary JSON value. */
    data class Override(val place: Int, val key: String, val value: JsonElement)

    @Provide
    fun overrides(): Arbitrary<List<Override>> {
        val names = listOf(
            "model", "systemPrompt", "tools", "allowedTools", "skills", "maxIterations",
            "maxTokens", "timeoutSeconds", "actorId", "temperature", "runtimeSessionId", "harnessArn",
        )
        val key: Arbitrary<String> = Combinators.combine(
            Arbitraries.of(names),
            Arbitraries.of(CaseStyle.entries),
        ).`as` { name, style -> style.apply(name) }
        val value: Arbitrary<JsonElement> = Arbitraries.oneOf(
            listOf(
                Arbitraries.strings().ofMaxLength(20).map<JsonElement> { JsonPrimitive(it) },
                Arbitraries.integers().map<JsonElement> { JsonPrimitive(it) },
                Arbitraries.of(true, false).map<JsonElement> { JsonPrimitive(it) },
                Arbitraries.just<JsonElement>(JsonNull),
                Arbitraries.strings().ofMaxLength(10).list().ofMaxSize(3)
                    .map<JsonElement> { JsonArray(it.map(::JsonPrimitive)) },
                Arbitraries.strings().ofMaxLength(10)
                    .map<JsonElement> { JsonObject(mapOf("model" to JsonPrimitive(it), "tools" to JsonArray(emptyList()))) },
            ),
        )
        return Combinators.combine(Arbitraries.integers().between(0, 3), key, value)
            .`as`(::Override)
            .list().ofMaxSize(12)
    }

    private enum class CaseStyle(val apply: (String) -> String) {
        ORIGINAL({ it }),
        LOWER({ it.lowercase() }),
        UPPER({ it.uppercase() }),
        SNAKE({ name -> name.replace(Regex("([A-Z])")) { "_" + it.value.lowercase() } }),
        CAPITALISED({ it.replaceFirstChar(Char::uppercaseChar) }),
    }

    /** Valid base body with overrides spliced into the top level, exam context, an option and a chunk. */
    private fun baseBody(overrides: List<Override>): String {
        fun extras(place: Int) = overrides.filter { it.place == place }.associate { it.key to it.value }
        val body = JsonObject(
            mapOf(
                "stem" to JsonPrimitive("What does S3 provide?"),
                "format" to JsonPrimitive("SINGLE_ANSWER"),
                "options" to JsonArray(
                    listOf(
                        JsonObject(
                            mapOf(
                                "id" to JsonPrimitive("a"),
                                "text" to JsonPrimitive("Object storage"),
                                "isCorrect" to JsonPrimitive(true),
                            ) + extras(2),
                        ),
                        JsonObject(
                            mapOf("id" to JsonPrimitive("b"), "text" to JsonPrimitive("A database"), "isCorrect" to JsonPrimitive(false)),
                        ),
                    ),
                ),
                "examContext" to JsonObject(mapOf("examName" to JsonPrimitive("AIF-C01")) + extras(1)),
                "referenceChunks" to JsonArray(
                    listOf(
                        JsonObject(mapOf("chunkId" to JsonPrimitive("c-1"), "text" to JsonPrimitive("Chunk text.")) + extras(3)),
                    ),
                ),
            ) + extras(0),
        )
        return body.toString()
    }

    // ---- Property 7 -------------------------------------------------------------------------

    /** Distinct sentinel per submitted field. */
    data class Sentinels(val values: Map<String, String>)

    @Provide
    fun sentinels(): Arbitrary<Sentinels> {
        val labels = listOf("stem", "optid", "opttext", "expl", "ename", "ecode", "obj", "style", "ref", "cid", "ctext", "csrc")
        return Arbitraries.strings().withCharRange('a', 'f').numeric().ofLength(24).list().ofSize(labels.size)
            .uniqueElements()
            .map { tails -> Sentinels(labels.zip(tails) { label, tail -> label to "SENTINEL-$label-$tail" }.toMap()) }
    }

    private fun contentBody(s: Sentinels): String {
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
                                "chunkId" to JsonPrimitive(v.getValue("cid")),
                                "text" to JsonPrimitive(v.getValue("ctext")),
                                "source" to JsonPrimitive(v.getValue("csrc")),
                            ),
                        ),
                    ),
                ),
            ),
        ).toString()
    }

    @Property(tries = 150)
    fun `neither the handler nor the runner logs any submitted content`(
        @ForAll("sentinels") sentinels: Sentinels,
    ) {
        val logger = LoggerFactory.getLogger("nl.vintik.examspector") as Logger
        logger.level = Level.TRACE
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            val leak = sentinels.values.getValue("stem")
            val body = contentBody(sentinels)
            val ok = agentOf { _, _ -> AgentTranscript(emptyList(), StopReason.END_TURN) }

            // Success path, then each failure path; the failure messages themselves embed content.
            exercise(body, invokerFails = false, agent = ok, leak = leak)
            exercise(body, invokerFails = true, agent = ok, leak = leak)
            exercise(body, invokerFails = false, agent = agentOf { _, _ -> error("agent down $leak") }, leak = leak)
            exercise(
                body,
                invokerFails = false,
                agent = agentOf { _, request -> error("agent saw ${request.question.stem}") },
                leak = leak,
            )
            val malformed = MemoryStore()
            post(InspectionApiHandler(malformed, malformed, noopInvoker()) { fixedId }, body.dropLast(1))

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

    private fun noopInvoker() = object : LambdaInvokerPort {
        override suspend fun invokeRunner(inspectionId: InspectionId) = Unit
    }

    private fun exercise(body: String, invokerFails: Boolean, agent: AgentPort, leak: String) {
        val store = MemoryStore()
        val invoker = object : LambdaInvokerPort {
            override suspend fun invokeRunner(inspectionId: InspectionId) {
                if (invokerFails) error("invoke failed $leak")
            }
        }
        val response = post(InspectionApiHandler(store, store, invoker) { fixedId }, body)
        assertEquals(if (invokerFails) 500 else 202, response.statusCode)
        assertFalse(response.body.contains(leak))
        if (!invokerFails) {
            val runner = InspectionRunner(store, agent, AgentRequestBuilder(config), SessionIdGenerator()) { true }
            runBlocking { runner.run(fixedId) }
        }
    }
}
