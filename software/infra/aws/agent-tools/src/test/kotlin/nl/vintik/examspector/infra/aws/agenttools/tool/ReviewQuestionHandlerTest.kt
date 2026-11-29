package nl.vintik.examspector.infra.aws.agenttools.tool

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.application.usecase.ReviewQuestionUseCase
import nl.vintik.examspector.domain.model.ExamContext
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.infra.aws.agenttools.ReviewQuestionLambda
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReviewQuestionHandlerTest {
    private val useCase = mockk<ReviewQuestionUseCase>()
    private val original = QuestionUnderReview(
        stem = "Which is a storage service?",
        options = listOf(QuestionOption("A", "S3", true), QuestionOption("B", "EC2", false)),
        format = QuestionFormat.MULTIPLE_CHOICE,
        examContext = ExamContext(examName = "AIF"),
    )
    private val store = FakeOriginals.holding(original)
    private val handler = ReviewQuestionHandler(useCase, store)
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

    private fun event(id: String = INSPECTION_ID, extra: Map<String, Any?> = emptyMap()) =
        mapOf<String, Any?>("inspectionId" to id) + extra

    @Test
    fun `valid id loads the stored original, delegates exactly once and returns the encoded report`() {
        coEvery { useCase.execute(any()) } returns ReviewOutcome.Reviewed(ReviewReport(assessments = emptyList()))

        val result = handler.handle(event())

        assertEquals("SUCCEEDED", result["status"])
        val data = result["data"] as Map<*, *>
        assertEquals(true, data["reviewed"])
        assertEquals(emptyList<Any?>(), (data["report"] as Map<*, *>)["assessments"])
        // The use case receives the STORED question, with its stored exam context (F-006, F-007).
        coVerify(exactly = 1) { useCase.execute(original) }
        assertEquals(1, store.reads)
    }

    @Test
    fun `a question payload sent by the agent is ignored and never reaches the use case`() {
        coEvery { useCase.execute(any()) } returns ReviewOutcome.Reviewed(ReviewReport(assessments = emptyList()))

        handler.handle(
            event(
                extra = mapOf(
                    "stem" to "A different stem the agent typed",
                    "format" to "MULTIPLE_CHOICE",
                    "options" to listOf(mapOf("id" to "A", "text" to "x", "isCorrect" to true)),
                    "examContext" to mapOf("examName" to "OTHER"),
                ),
            ),
        )

        coVerify(exactly = 1) { useCase.execute(original) }
        coVerify(exactly = 0) { useCase.execute(match<QuestionUnderReview> { it.stem != original.stem }) }
    }

    @Test
    fun `structural rejection is returned as violations`() {
        coEvery { useCase.execute(any()) } returns ReviewOutcome.StructurallyRejected(emptyList())
        val data = handler.handle(event())["data"] as Map<*, *>
        assertEquals(false, data["reviewed"])
    }

    @Test
    fun `malformed ids fail before any store read or model call`() {
        val malformed = listOf(
            emptyMap(),
            mapOf("inspectionId" to 5),
            event(id = "too-short"),
            event(id = "A".repeat(22) + "#chunk"),
            event(id = "A".repeat(22) + "/x"),
            event(id = "A".repeat(22) + " x"),
            event(id = "A".repeat(65)),
        )
        malformed.forEach {
            assertEquals(mapOf("status" to "FAILED", "reason" to "INVALID_ARGUMENTS"), handler.handle(it))
        }
        assertEquals(0, store.reads, "a malformed id must not reach the store")
        coVerify(exactly = 0) { useCase.execute(any()) }
    }

    @Test
    fun `an unknown inspection is the fixed NOT_FOUND failure and the use case is not called`() {
        val result = handler.handle(event(id = "B".repeat(22)))
        assertEquals(mapOf("status" to "FAILED", "reason" to "NOT_FOUND"), result)
        coVerify(exactly = 0) { useCase.execute(any()) }
    }

    @Test
    fun `delegate exception becomes fixed INTERNAL failure and logs stay content-free`() {
        val secret = "SECRET-STEM-4e1d"
        coEvery { useCase.execute(any()) } throws IllegalStateException(secret)

        val result = handler.handle(event())

        assertEquals(mapOf("status" to "FAILED", "reason" to "INTERNAL"), result)
        val logged = appender.list.joinToString("\n") { it.formattedMessage + it.throwableProxy }
        assertTrue(logged.contains("tool=REVIEW_QUESTION"))
        assertFalse(logged.contains(secret))
        assertFalse(logged.contains(original.stem), "the stored question must never be logged")
    }

    @Test
    fun `lambda entry point warms up without a store read or model call and delegates`() {
        coEvery { useCase.execute(any()) } returns ReviewOutcome.Reviewed(ReviewReport(assessments = emptyList()))
        val lambdaStore = FakeOriginals.holding(original)
        val result = ReviewQuestionLambda(useCase, lambdaStore).handleRequest(event(), mockk(relaxed = true))
        assertEquals("SUCCEEDED", result["status"])
        assertEquals(1, lambdaStore.reads, "only the real request reads the store; construction and priming do not")
    }

    private val expectedDigest = QuestionDigest.of(original).value

    @Test
    fun `reviewed result carries the digest of the stored original`() {
        coEvery { useCase.execute(any()) } returns ReviewOutcome.Reviewed(ReviewReport(assessments = emptyList()))
        val data = handler.handle(event())["data"] as Map<*, *>
        assertEquals(expectedDigest, data["digest"])
        // The runner digests the original WITH its exam context attached; the digest ignores the context.
        assertEquals(expectedDigest, QuestionDigest.of(original.copy(examContext = null)).value)
    }

    @Test
    fun `structural rejection also carries the digest of the stored original`() {
        coEvery { useCase.execute(any()) } returns ReviewOutcome.StructurallyRejected(emptyList())
        val data = handler.handle(event())["data"] as Map<*, *>
        assertEquals(expectedDigest, data["digest"])
    }
}
