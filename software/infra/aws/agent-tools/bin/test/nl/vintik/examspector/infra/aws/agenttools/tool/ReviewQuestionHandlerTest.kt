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
    private val handler = ReviewQuestionHandler(useCase)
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

    private fun event(stem: String = "Which is a storage service?", extra: Map<String, Any?> = emptyMap()) = mapOf(
        "stem" to stem,
        "format" to "MULTIPLE_CHOICE",
        "options" to listOf(
            mapOf("id" to "A", "text" to "S3", "isCorrect" to true),
            mapOf("id" to "B", "text" to "EC2", "isCorrect" to false),
        ),
    ) + extra

    @Test
    fun `valid input delegates exactly once and returns the encoded report`() {
        coEvery { useCase.execute(any()) } returns ReviewOutcome.Reviewed(ReviewReport(assessments = emptyList()))

        val result = handler.handle(
            event(extra = mapOf("examContext" to mapOf("examName" to "AIF", "targetDifficulty" to "ASSOCIATE"))),
        )

        assertEquals("SUCCEEDED", result["status"])
        val data = result["data"] as Map<*, *>
        assertEquals(true, data["reviewed"])
        assertEquals(emptyList<Any?>(), (data["report"] as Map<*, *>)["assessments"])
        coVerify(exactly = 1) {
            useCase.execute(
                match<QuestionUnderReview> {
                    it.stem == "Which is a storage service?" && it.examContext?.examName == "AIF"
                },
            )
        }
    }

    @Test
    fun `structural rejection is returned as violations`() {
        coEvery { useCase.execute(any()) } returns ReviewOutcome.StructurallyRejected(emptyList())
        val data = handler.handle(event())["data"] as Map<*, *>
        assertEquals(false, data["reviewed"])
    }

    @Test
    fun `malformed arguments never reach the delegate`() {
        val malformed = listOf(
            emptyMap(),
            mapOf("stem" to "s"),
            event() + ("format" to "NOPE"),
            event() + ("examContext" to "not-an-object"),
            event() + ("options" to "nope"),
        )
        malformed.forEach {
            assertEquals(mapOf("status" to "FAILED", "reason" to "INVALID_ARGUMENTS"), handler.handle(it))
        }
        coVerify(exactly = 0) { useCase.execute(any()) }
    }

    @Test
    fun `delegate exception becomes fixed INTERNAL failure and logs stay content-free`() {
        val secret = "SECRET-STEM-4e1d"
        coEvery { useCase.execute(any()) } throws IllegalStateException(secret)

        val result = handler.handle(event(stem = secret))

        assertEquals(mapOf("status" to "FAILED", "reason" to "INTERNAL"), result)
        val logged = appender.list.joinToString("\n") { it.formattedMessage + it.throwableProxy }
        assertTrue(logged.contains("tool=REVIEW_QUESTION"))
        assertFalse(logged.contains(secret))
    }

    @Test
    fun `lambda entry point warms up without a model call and delegates`() {
        coEvery { useCase.execute(any()) } returns ReviewOutcome.Reviewed(ReviewReport(assessments = emptyList()))
        val result = ReviewQuestionLambda(useCase).handleRequest(event(), mockk(relaxed = true))
        assertEquals("SUCCEEDED", result["status"])
    }

    private val expectedDigest = QuestionDigest.of(
        QuestionUnderReview(
            stem = "Which is a storage service?",
            options = listOf(QuestionOption("A", "S3", true), QuestionOption("B", "EC2", false)),
            format = QuestionFormat.MULTIPLE_CHOICE,
        ),
    ).value

    @Test
    fun `reviewed result carries the digest of its own input and exam context does not change it`() {
        coEvery { useCase.execute(any()) } returns ReviewOutcome.Reviewed(ReviewReport(assessments = emptyList()))
        val plain = handler.handle(event())["data"] as Map<*, *>
        val withContext = handler.handle(event(extra = mapOf("examContext" to mapOf("examName" to "AIF"))))["data"] as Map<*, *>
        assertEquals(expectedDigest, plain["digest"])
        assertEquals(expectedDigest, withContext["digest"])
    }

    @Test
    fun `structural rejection also carries the digest and a different question gives a different digest`() {
        coEvery { useCase.execute(any()) } returns ReviewOutcome.StructurallyRejected(emptyList())
        val data = handler.handle(event())["data"] as Map<*, *>
        assertEquals(expectedDigest, data["digest"])
        val other = handler.handle(event(stem = "Another stem?"))["data"] as Map<*, *>
        assertFalse(other["digest"] == expectedDigest)
    }
}
