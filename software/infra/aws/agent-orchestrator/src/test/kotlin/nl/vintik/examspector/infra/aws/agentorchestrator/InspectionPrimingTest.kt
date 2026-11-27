package nl.vintik.examspector.infra.aws.agentorchestrator

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.mockk.mockk
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.VerdictOutcome
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.application.port.ReferenceChunkPort
import nl.vintik.examspector.agent.application.port.RepairStorePort
import nl.vintik.examspector.agent.application.port.StoredInspection
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.RepairProposal
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.slf4j.LoggerFactory
import java.security.SecureRandom
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Behaviour of the SnapStart priming hooks: the checkpoint warm-up runs with no network and touches no
 * port, clock-, random- or caller-derived state. Whether the handler registers the hook at all is the
 * separate wiring test (task 9.6).
 */
class InspectionPrimingTest {

    private val calls = mutableListOf<String>()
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

    private val chunkPort = object : ReferenceChunkPort {
        override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) {
            calls += "create"
        }

        override suspend fun chunk(inspectionId: InspectionId, chunkId: ChunkId): ReferenceChunk? {
            calls += "chunk"
            return null
        }
    }
    private val storePort = object : RepairStorePort {
        override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) = error("not expected")
        override suspend fun snapshot(inspectionId: InspectionId) = null.also { calls += "snapshot" }
        override suspend fun markRunning(inspectionId: InspectionId) { calls += "markRunning" }
        override suspend fun load(inspectionId: InspectionId): StoredInspection? = null.also { calls += "load" }
        override suspend fun complete(inspectionId: InspectionId, outcome: VerdictOutcome) { calls += "complete" }
        override suspend fun fail(inspectionId: InspectionId, reason: FailureReason) { calls += "fail" }
    }
    private val invoker = object : LambdaInvokerPort {
        override suspend fun invokeRunner(inspectionId: InspectionId) {
            calls += "invoke"
        }
    }

    private fun primingLines() = appender.list.map { it.formattedMessage }.filter { it.startsWith("SnapStart priming") }

    /** Runs the handler's private checkpoint warm-up, as the registered hook would. */
    private fun warmUp(handler: Any) {
        handler.javaClass.getDeclaredMethod("warmUp").apply { isAccessible = true }.invoke(handler)
    }

    @Test
    fun `priming hook runs the warm-up and logs its own content-free line`() {
        var ran = 0
        InspectionPriming("Probe") { ran++ }.beforeCheckpoint(mockk(relaxed = true))

        assertEquals(1, ran)
        assertEquals(listOf("SnapStart priming complete handler=Probe"), primingLines())
    }

    @Test
    fun `api handler checkpoint warm-up uses no port and draws no randomness`() {
        var randomDrawn = false
        val ids = InspectionIdGenerator { SecureRandom().also { randomDrawn = true } }
        val handler = InspectionApiHandler(chunkPort, storePort, invoker, ids)

        warmUp(handler)

        assertTrue(calls.isEmpty(), "warm-up touched a port: $calls")
        assertTrue(!randomDrawn, "SecureRandom must stay lazy")
        assertTrue(handler.javaClass.simpleName.isNotEmpty())
    }

    @Test
    fun `runner handler checkpoint warm-up never calls the runner`() {
        // A strict mock throws on any call, so a runner invocation would fail the checkpoint.
        val handler = InspectionRunnerHandler(mockk<InspectionRunner>())

        warmUp(handler)

        assertTrue(calls.isEmpty())
        assertTrue(handler.javaClass.simpleName.isNotEmpty())
    }
}
