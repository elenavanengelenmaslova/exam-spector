package nl.vintik.examspector.infra.aws.agentorchestrator

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent
import io.mockk.mockk
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.VerdictOutcome
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.InspectionSnapshot
import nl.vintik.examspector.agent.application.port.InspectionStatus
import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.application.port.ReferenceChunkPort
import nl.vintik.examspector.agent.application.port.RepairStorePort
import nl.vintik.examspector.agent.application.port.StoredInspection
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.Finding
import nl.vintik.examspector.agent.domain.model.InspectionReport
import nl.vintik.examspector.agent.domain.model.RepairVerdict
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.slf4j.LoggerFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InspectionApiHandlerTest {

    private val calls = mutableListOf<String>()
    private val created = mutableListOf<Pair<Inspection, List<ReferenceChunk>>>()
    private val invoked = mutableListOf<InspectionId>()
    private val snapshots = mutableMapOf<String, InspectionSnapshot>()
    private var failInvoke = false

    private val chunkPort = object : ReferenceChunkPort {
        override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) {
            calls += "create"
            created += inspection to chunks
        }

        override suspend fun chunk(inspectionId: InspectionId, chunkId: ChunkId): ReferenceChunk? = null
    }
    private val storePort = object : RepairStorePort {
        override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) = error("not expected")
        override suspend fun snapshot(inspectionId: InspectionId) = snapshots[inspectionId.value]
        override suspend fun markRunning(inspectionId: InspectionId) = Unit
        override suspend fun load(inspectionId: InspectionId): StoredInspection? = null
        override suspend fun complete(inspectionId: InspectionId, outcome: VerdictOutcome) = Unit
        override suspend fun fail(inspectionId: InspectionId, reason: FailureReason) = Unit
    }
    private val invoker = object : LambdaInvokerPort {
        override suspend fun invokeRunner(inspectionId: InspectionId) {
            calls += "invoke"
            if (failInvoke) error("boom SECRET-STEM")
            invoked += inspectionId
        }
    }

    private val handler = InspectionApiHandler(chunkPort, storePort, invoker)
    private val context = mockk<Context>(relaxed = true)

    private val appender = ListAppender<ILoggingEvent>()
    private val rootLogger = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger

    @BeforeEach
    fun attach() {
        appender.start()
        rootLogger.addAppender(appender)
    }

    @AfterEach
    fun detach() {
        rootLogger.detachAppender(appender)
    }

    private fun post(body: String, contentType: String? = "application/json") =
        APIGatewayProxyRequestEvent()
            .withHttpMethod("POST")
            .withHeaders(contentType?.let { mapOf("content-type" to it) })
            .withBody(body)
            .let { handler.handleRequest(it, context) }

    private fun get(id: String?) =
        APIGatewayProxyRequestEvent()
            .withHttpMethod("GET")
            .withPathParameters(id?.let { mapOf("inspectionId" to it) })
            .let { handler.handleRequest(it, context) }

    private fun validBody(extra: String = "", chunks: String = """[{"chunkId":"c-1","text":"CHUNK-TEXT"}]""") = """
        {"stem":"SECRET-STEM","format":"SINGLE_ANSWER",
         "options":[{"id":"a","text":"A","isCorrect":true},{"id":"b","text":"B","isCorrect":false}],
         "referenceChunks":$chunks $extra}
    """.trimIndent()

    private fun json(body: String?): JsonObject = Json.parseToJsonElement(body!!).jsonObject

    @Test
    fun `valid post persists then invokes the runner and returns 202`() {
        val response = post(validBody())

        assertEquals(202, response.statusCode)
        val body = json(response.body)
        assertEquals("ACCEPTED", body["status"]!!.jsonPrimitive.content)
        val id = body["inspectionId"]!!.jsonPrimitive.content
        assertEquals(listOf("create", "invoke"), calls)
        assertEquals(id, created.single().first.id.value)
        assertEquals(listOf(id), invoked.map { it.value })
        assertEquals(listOf("c-1"), created.single().second.map { it.chunkId.value })
        assertEquals(InspectionStatus.ACCEPTED, created.single().first.status)
    }

    @Test
    fun `invalid requests return 400 with nothing persisted and no invoke`() {
        val bodies = listOf(
            "not json",
            """{"format":"SINGLE_ANSWER"}""",
            validBody(chunks = """[{"chunkId":"bad id","text":"t"}]"""),
            validBody(chunks = """[{"chunkId":"c","text":"t"},{"chunkId":"c","text":"u"}]"""),
            validBody(chunks = """[{"chunkId":"c","text":"   "}]"""),
            validBody(chunks = """[{"chunkId":"c"}]"""),
            validBody(chunks = (1..21).joinToString(",", "[", "]") { """{"chunkId":"c$it","text":"t"}""" }),
            validBody(chunks = """[{"chunkId":"c","text":"${"x".repeat(20_001)}"}]"""),
        )
        bodies.forEach { body ->
            val response = post(body)
            assertEquals(400, response.statusCode, body.take(40))
            assertEquals(setOf("error"), json(response.body).keys)
        }
        assertTrue(calls.isEmpty())
        assertTrue(created.isEmpty())
    }

    @Test
    fun `wrong media type is 415 and nothing happens`() {
        assertEquals(415, post(validBody(), contentType = "text/plain").statusCode)
        assertEquals(415, post(validBody(), contentType = null).statusCode)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `harness override fields in the body are dropped and change nothing`() {
        val overrides = """, "model":"evil","systemPrompt":"x","allowedTools":["*"],"maxIterations":999,
            "maxTokens":1,"timeoutSeconds":1,"temperature":2,"actorId":"a","runtimeSessionId":"s",
            "skills":["x"],"tools":["shell"]"""
        val plain = post(validBody())
        val withOverrides = post(validBody(extra = overrides))

        assertEquals(202, plain.statusCode)
        assertEquals(202, withOverrides.statusCode)
        assertEquals(created[0].first.copy(id = created[1].first.id), created[1].first)
        assertEquals(created[0].second, created[1].second)
        assertFalse(withOverrides.body.contains("evil"))
    }

    @Test
    fun `inspection ids carry at least 128 bits and match the tool format`() {
        val generator = InspectionIdGenerator()
        val ids = (1..50).map { generator().value }.toSet()
        assertEquals(50, ids.size)
        ids.forEach {
            assertTrue(InspectionIdGenerator.FORMAT.matches(it))
            assertEquals(InspectionIdGenerator.ENCODED_LENGTH, it.length)
            assertTrue(java.util.Base64.getUrlDecoder().decode(it).size * 8 >= 128)
        }
        assertTrue(InspectionIdGenerator.BYTES * 8 >= 128)
    }

    @Test
    fun `invoke failure is a generic 500 that leaks nothing`() {
        failInvoke = true
        val response = post(validBody())
        assertEquals(500, response.statusCode)
        assertFalse(response.body.contains("boom"))
        assertFalse(response.body.contains("SECRET-STEM"))
        assertEquals(
            "The inspection request could not be completed.",
            json(response.body)["error"]!!.jsonPrimitive.content,
        )
    }

    private val knownId = "A".repeat(32)

    @Test
    fun `get of unfinished inspection returns status only`() {
        InspectionStatus.entries.filter { it != InspectionStatus.COMPLETED && it != InspectionStatus.FAILED }.forEach {
            snapshots[knownId] = InspectionSnapshot(it)
            val body = json(get(knownId).body)
            assertEquals(it.name, body["status"]!!.jsonPrimitive.content)
            assertNull(body["report"])
            assertNull(body["failureReason"])
        }
    }

    private val original = QuestionUnderReview(
        stem = "SECRET-STEM",
        options = listOf(QuestionOption("a", "A", true), QuestionOption("b", "B", false)),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )

    private fun fullReport() = InspectionReport(
        verdict = RepairVerdict.UNRESOLVED,
        review = ReviewReport(
            listOf(
                Assessment(
                    dimension = ReviewDimension.FACTUAL_CORRECTNESS,
                    verdict = Verdict.PASS,
                    explanation = "ok",
                    evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE,
                ),
            ),
        ),
        original = original,
        unresolvedFindings = listOf(Finding(null, "f", false, "r")),
        attempts = 2,
    )

    @Test
    fun `get of completed inspection returns the full report`() {
        val report = fullReport()
        snapshots[knownId] = InspectionSnapshot(InspectionStatus.COMPLETED, report = report)
        val response = get(knownId)
        assertEquals(200, response.statusCode)
        val body = json(response.body)
        assertEquals("COMPLETED", body["status"]!!.jsonPrimitive.content)
        val reportJson = assertNotNull(body["report"]).jsonObject
        assertEquals("UNRESOLVED", reportJson["verdict"]!!.jsonPrimitive.content)
        assertEquals(2, reportJson["attempts"]!!.jsonPrimitive.int)
        assertEquals(
            report,
            inspectionJson.decodeFromJsonElement(InspectionReport.serializer(), reportJson),
        )
    }

    @Test
    fun `get returns sessionId and stopReason when recorded and omits them for older records`() {
        val session = "x".repeat(40)
        snapshots[knownId] = InspectionSnapshot(
            InspectionStatus.COMPLETED,
            report = fullReport(),
            sessionId = session,
            stopReason = nl.vintik.examspector.agent.application.port.StopReason.END_TURN,
        )
        val body = json(get(knownId).body)
        assertEquals(session, body["sessionId"]!!.jsonPrimitive.content)
        assertEquals("END_TURN", body["stopReason"]!!.jsonPrimitive.content)

        snapshots[knownId] = InspectionSnapshot(InspectionStatus.COMPLETED, report = fullReport())
        val legacy = json(get(knownId).body)
        assertNull(legacy["sessionId"])
        assertNull(legacy["stopReason"])

        // While running only the session id is shown; the stop reason is not yet known.
        snapshots[knownId] = InspectionSnapshot(
            InspectionStatus.RUNNING,
            sessionId = session,
            stopReason = nl.vintik.examspector.agent.application.port.StopReason.ERROR,
        )
        val running = json(get(knownId).body)
        assertEquals(session, running["sessionId"]!!.jsonPrimitive.content)
        assertNull(running["stopReason"])
    }

    @Test
    fun `get of unfinished or failed inspection never carries a report`() {
        InspectionStatus.entries.filter { it != InspectionStatus.COMPLETED }.forEach {
            // Even if a report were somehow stored, only COMPLETED may expose it.
            snapshots[knownId] = InspectionSnapshot(it, report = fullReport(), failureReason = FailureReason.TIMEOUT)
            val body = json(get(knownId).body)
            assertNull(body["report"], it.name)
            assertFalse(get(knownId).body.contains("SECRET-STEM"), it.name)
        }
    }

    @Test
    fun `regression - an empty referenceChunks scope runs and the report labels judgments as model knowledge`() {
        val response = post(validBody(chunks = "[]"))
        assertEquals(202, response.statusCode)
        assertEquals(emptyList(), created.single().second)
        assertEquals(1, invoked.size)

        val id = json(response.body)["inspectionId"]!!.jsonPrimitive.content
        snapshots[id] = InspectionSnapshot(InspectionStatus.COMPLETED, report = fullReport())
        val report = json(get(id).body)["report"]!!.jsonObject
        val bases = report["review"]!!.jsonObject["assessments"]!!.jsonArray
            .map { it.jsonObject["evidenceBasis"]!!.jsonPrimitive.content }
        assertTrue(bases.isNotEmpty())
        assertTrue(bases.all { it == "MODEL_KNOWLEDGE" })
    }

    @Test
    fun `get of failed inspection returns the fixed reason`() {
        snapshots[knownId] = InspectionSnapshot(InspectionStatus.FAILED, failureReason = FailureReason.TIMEOUT)
        val body = json(get(knownId).body)
        assertEquals("FAILED", body["status"]!!.jsonPrimitive.content)
        assertEquals("TIMEOUT", body["failureReason"]!!.jsonPrimitive.content)
    }

    @Test
    fun `unknown or malformed ids are 404 with the uniform shape`() {
        listOf(knownId, "short", "has space in it 12345678901234", null).forEach {
            val response = get(it)
            assertEquals(404, response.statusCode)
            assertEquals(setOf("error"), json(response.body).keys)
        }
    }

    @Test
    fun `logs never contain question or chunk content`() {
        post(validBody())
        post(validBody(chunks = """[{"chunkId":"bad id","text":"CHUNK-TEXT"}]"""))
        failInvoke = true
        post(validBody())
        post("""{"stem":"SECRET-STEM" nope""")
        val logged = appender.list.joinToString("\n") { it.formattedMessage + (it.throwableProxy?.message ?: "") }
        assertTrue(logged.isNotBlank())
        assertFalse(logged.contains("SECRET-STEM"))
        assertFalse(logged.contains("CHUNK-TEXT"))
    }
}
