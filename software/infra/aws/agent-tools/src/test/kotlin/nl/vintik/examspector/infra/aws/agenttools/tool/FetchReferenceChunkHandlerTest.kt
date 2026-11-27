package nl.vintik.examspector.infra.aws.agenttools.tool

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import nl.vintik.examspector.agent.application.decision.ToolPayload
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.application.port.ReferenceChunkPort
import nl.vintik.examspector.agent.domain.model.ChunkId
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FetchReferenceChunkHandlerTest {
    private class FakePort : ReferenceChunkPort {
        val store = mutableMapOf<Pair<String, String>, ReferenceChunk>()
        var reads = 0

        override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) =
            chunks.forEach { store[inspection.id.value to it.chunkId.value] = it }

        override suspend fun chunk(inspectionId: InspectionId, chunkId: ChunkId): ReferenceChunk? {
            reads++
            return store[inspectionId.value to chunkId.value]
        }
    }

    private val mine = "A".repeat(22)
    private val other = "B".repeat(22)
    private val sentinel = "CHUNK-TEXT-SENTINEL-42"
    private val port = FakePort().apply {
        store[mine to "c1"] = ReferenceChunk(ChunkId("c1"), sentinel, "guide")
        store[other to "secret"] = ReferenceChunk(ChunkId("secret"), "OTHER-INSPECTION-TEXT")
    }
    private val handler = FetchReferenceChunkHandler(port)
    private val appender = ListAppender<ILoggingEvent>()
    private val rootLogger = LoggerFactory.getLogger("nl.vintik.examspector") as Logger

    @BeforeEach
    fun attach() {
        rootLogger.level = Level.DEBUG
        appender.start()
        rootLogger.addAppender(appender)
    }

    @AfterEach
    fun detach() {
        rootLogger.detachAppender(appender)
    }

    private fun call(inspectionId: Any?, chunkId: Any?) =
        handler.handle(mapOf("inspectionId" to inspectionId, "chunkId" to chunkId))

    @Test
    fun `in-scope chunk returns its text`() {
        val result = call(mine, "c1")
        assertEquals("SUCCEEDED", result["status"])
        val data = result["data"] as Map<*, *>
        assertEquals("c1", data["chunkId"])
        assertEquals(sentinel, data["text"])
        assertEquals("guide", data["source"])
    }

    @Test
    fun `payload exposes only the chunk id`() {
        val output = FetchReferenceChunkOutput("c1", sentinel)
        assertEquals(ToolPayload.ReferenceChunkFetched(ChunkId("c1")), output.toPayload())
    }

    @Test
    fun `other inspection and nonexistent chunk return the same fixed failure`() {
        val expected = mapOf("status" to "FAILED", "reason" to "NOT_FOUND")
        assertEquals(expected, call(mine, "secret"))
        assertEquals(expected, call(mine, "does-not-exist"))
        assertEquals(expected, call("C".repeat(22), "c1"))
        assertFalse(call(mine, "secret").toString().contains("OTHER-INSPECTION-TEXT"))
    }

    @Test
    fun `malformed ids are rejected without touching the store`() {
        val invalid = mapOf("status" to "FAILED", "reason" to "INVALID_ARGUMENTS")
        val bad = listOf(
            mine to "",
            mine to "has space",
            mine to "CHUNK#c1",
            mine to "a".repeat(65),
            "short" to "c1",
            "INSPECTION#$mine" to "c1",
            "$mine/../x" to "c1",
        )
        bad.forEach { (i, c) -> assertEquals(invalid, call(i, c), "$i / $c") }
        assertEquals(invalid, handler.handle(mapOf("chunkId" to "c1")))
        assertEquals(invalid, call(null, "c1"))
        assertEquals(0, port.reads)
    }

    @Test
    fun `store failure becomes fixed INTERNAL failure`() {
        val failing = FetchReferenceChunkHandler(object : ReferenceChunkPort {
            override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) = Unit
            override suspend fun chunk(inspectionId: InspectionId, chunkId: ChunkId): ReferenceChunk? =
                error("boom $sentinel")
        })
        val result = failing.handle(mapOf("inspectionId" to mine, "chunkId" to "c1"))
        assertEquals(mapOf("status" to "FAILED", "reason" to "INTERNAL"), result)
        assertFalse(appender.list.joinToString { it.formattedMessage + it.throwableProxy }.contains(sentinel))
    }

    @Test
    fun `logs never contain chunk text`() {
        call(mine, "c1")
        call(mine, "missing")
        val logged = appender.list.joinToString("\n") { it.formattedMessage }
        assertTrue(logged.contains("tool=FETCH_REFERENCE_CHUNK"))
        assertFalse(logged.contains(sentinel))
    }
}
