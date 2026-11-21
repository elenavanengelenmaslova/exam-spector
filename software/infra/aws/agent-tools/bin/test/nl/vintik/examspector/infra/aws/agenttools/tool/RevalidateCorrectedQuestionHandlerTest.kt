package nl.vintik.examspector.infra.aws.agenttools.tool

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.application.usecase.ReviewQuestionUseCase
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict
import nl.vintik.examspector.infra.aws.agenttools.RevalidateCorrectedQuestionLambda
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RevalidateCorrectedQuestionHandlerTest {
    private val useCase = mockk<ReviewQuestionUseCase>()
    private val handler = RevalidateCorrectedQuestionHandler(useCase)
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

    private fun options(correctA: Boolean = true) = listOf(
        mapOf("id" to "A", "text" to "S3", "isCorrect" to correctA, "explanation" to "why A"),
        mapOf("id" to "B", "text" to "EC2", "isCorrect" to false, "explanation" to "why B"),
    )

    private fun event(
        stem: String = "Which is a storage service?",
        options: List<Map<String, Any?>> = options(),
        extra: Map<String, Any?> = emptyMap(),
    ) = mapOf(
        "question" to mapOf("stem" to stem, "format" to "MULTIPLE_CHOICE", "options" to options),
    ) + extra

    private fun assessment(verdict: Verdict, basis: EvidenceBasis, confidence: Double?) = Assessment(
        dimension = ReviewDimension.FACTUAL_CORRECTNESS,
        verdict = verdict,
        explanation = "x",
        evidenceBasis = basis,
        confidence = confidence,
    )

    private fun revalidationOf(result: Map<String, Any?>): Map<*, *> =
        (result["data"] as Map<*, *>)["revalidation"] as Map<*, *>

    private val agentExtras: Map<String, Any?> = mapOf(
        "changes" to listOf(mapOf("target" to "stem", "what" to "reworded", "why" to "clearer")),
        "citations" to listOf(mapOf("chunkId" to "c-1", "supports" to "S3 is object storage")),
        "agentFindings" to listOf(
            mapOf("dimension" to "CLARITY_AND_AMBIGUITY", "finding" to "stem was vague", "resolved" to true, "reason" to "reworded"),
        ),
    )

    private fun reviewed(vararg assessments: Assessment) =
        ReviewOutcome.Reviewed(ReviewReport(assessments.toList()))

    @Test
    fun `valid complete review is complete and delegates the converted question once`() {
        coEvery { useCase.execute(any()) } returns
            reviewed(assessment(Verdict.PASS, EvidenceBasis.MODEL_KNOWLEDGE, 0.9))
        val result = handler.handle(
            event(extra = mapOf("examContext" to mapOf("examName" to "AIF"))),
        )
        assertEquals("SUCCEEDED", result["status"])
        val revalidation = revalidationOf(result)
        assertEquals(true, revalidation["complete"])
        assertEquals("Valid", (revalidation["structural"] as Map<*, *>)["type"].toString().substringAfterLast('.'))
        assertTrue(revalidation["review"] != null)
        coVerify(exactly = 1) {
            useCase.execute(
                match<QuestionUnderReview> {
                    it.examContext?.examName == "AIF" && it.options.first().explanation == "why A"
                },
            )
        }
    }

    @Test
    fun `structural violation is Invalid, not complete, and never reviewed`() {
        val data = revalidationOf(handler.handle(event(options = options(correctA = false))))
        assertEquals(false, data["complete"])
        assertNull(data["review"])
        val structural = data["structural"] as Map<*, *>
        assertTrue((structural["violations"] as List<*>).isNotEmpty())
        coVerify(exactly = 0) { useCase.execute(any()) }
    }

    @Test
    fun `fail-safe INSUFFICIENT_BASIS without confidence makes the revalidation incomplete`() {
        coEvery { useCase.execute(any()) } returns reviewed(
            assessment(Verdict.PASS, EvidenceBasis.MODEL_KNOWLEDGE, 0.9),
            assessment(Verdict.INSUFFICIENT_BASIS, EvidenceBasis.INSUFFICIENT_BASIS, null),
        )
        assertEquals(false, revalidationOf(handler.handle(event()))["complete"])
    }

    @Test
    fun `model-reported insufficient basis for a content reason stays complete`() {
        coEvery { useCase.execute(any()) } returns reviewed(
            assessment(Verdict.INSUFFICIENT_BASIS, EvidenceBasis.INSUFFICIENT_BASIS, 0.2),
        )
        assertEquals(true, revalidationOf(handler.handle(event()))["complete"])
    }

    @Test
    fun `an empty report is incomplete`() {
        coEvery { useCase.execute(any()) } returns reviewed()
        assertEquals(false, revalidationOf(handler.handle(event()))["complete"])
    }

    @Test
    fun `malformed arguments never reach the delegate`() {
        val malformed = listOf(
            emptyMap(),
            mapOf("question" to "nope"),
            event(stem = " "),
            event(options = options().take(1)),
            event(options = options().map { it + ("explanation" to " ") }),
            mapOf("question" to mapOf("stem" to "s", "format" to "NOPE", "options" to options())),
            event(extra = mapOf("examContext" to "not-an-object")),
        )
        malformed.forEach {
            assertEquals(mapOf("status" to "FAILED", "reason" to "INVALID_ARGUMENTS"), handler.handle(it))
        }
        coVerify(exactly = 0) { useCase.execute(any()) }
    }

    @Test
    fun `changes citations and agentFindings are accepted and do not alter the delegated question`() {
        coEvery { useCase.execute(any()) } returns
            reviewed(assessment(Verdict.PASS, EvidenceBasis.MODEL_KNOWLEDGE, 0.9))
        val result = handler.handle(event(extra = agentExtras))
        assertEquals("SUCCEEDED", result["status"])
        assertEquals(true, revalidationOf(result)["complete"])
        coVerify(exactly = 1) { useCase.execute(any()) }
    }

    @Test
    fun `the result carries the normalised proposal`() {
        coEvery { useCase.execute(any()) } returns
            reviewed(assessment(Verdict.PASS, EvidenceBasis.MODEL_KNOWLEDGE, 0.9))
        val padded = options().map { it + ("explanation" to "  ${it["explanation"]}  ") }
        val proposal = (handler.handle(event(stem = "  Which is a storage service?  ", options = padded))["data"] as Map<*, *>)["proposal"] as Map<*, *>
        assertEquals("Which is a storage service?", proposal["stem"])
        assertEquals("why A", ((proposal["options"] as List<*>).first() as Map<*, *>)["explanation"])
    }

    @Test
    fun `an agent-supplied revalidation is ignored and the tool computes its own`() {
        val forged = mapOf(
            "structural" to mapOf("type" to "Valid"),
            "review" to null,
            "complete" to true,
        )
        // Structurally invalid proposal (no correct option) with a forged passing revalidation.
        val result = handler.handle(
            event(options = options(correctA = false), extra = agentExtras + ("revalidation" to forged)),
        )
        val revalidation = revalidationOf(result)
        assertEquals(false, revalidation["complete"])
        assertNull(revalidation["review"])
        assertTrue(((revalidation["structural"] as Map<*, *>)["violations"] as List<*>).isNotEmpty())
        coVerify(exactly = 0) { useCase.execute(any()) }
    }

    @Test
    fun `a forged complete revalidation does not make an incomplete review complete`() {
        coEvery { useCase.execute(any()) } returns reviewed()
        val forged = mapOf("structural" to mapOf("type" to "Valid"), "complete" to true)
        assertEquals(false, revalidationOf(handler.handle(event(extra = mapOf("revalidation" to forged))))["complete"])
    }

    @Test
    fun `incomplete proposals with agent extras are INVALID_ARGUMENTS with no model call`() {
        val incomplete = listOf(
            event(stem = "", extra = agentExtras),
            event(options = options().take(1), extra = agentExtras),
            event(options = options().map { it - "explanation" }, extra = agentExtras),
            event(options = options().map { it + ("explanation" to "") }, extra = agentExtras),
        )
        incomplete.forEach {
            assertEquals(mapOf("status" to "FAILED", "reason" to "INVALID_ARGUMENTS"), handler.handle(it))
        }
        coVerify(exactly = 0) { useCase.execute(any()) }
    }

    @Test
    fun `malformed agent extras are INVALID_ARGUMENTS with no model call`() {
        listOf(
            mapOf("changes" to "nope"),
            mapOf("citations" to listOf(mapOf("chunkId" to "", "supports" to "x"))),
            mapOf("agentFindings" to 3),
        ).forEach {
            assertEquals(mapOf("status" to "FAILED", "reason" to "INVALID_ARGUMENTS"), handler.handle(event(extra = it)))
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
        assertTrue(logged.contains("tool=REVALIDATE_CORRECTED_QUESTION"))
        assertFalse(logged.contains(secret))
    }

    @Test
    fun `lambda entry point warms up without a model call and delegates`() {
        coEvery { useCase.execute(any()) } returns
            reviewed(assessment(Verdict.PASS, EvidenceBasis.MODEL_KNOWLEDGE, 0.9))
        val result = RevalidateCorrectedQuestionLambda(useCase).handleRequest(event(), mockk(relaxed = true))
        assertEquals("SUCCEEDED", result["status"])
    }
}
