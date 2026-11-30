package nl.vintik.examspector.infra.aws.agenttools.tool

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import kotlinx.serialization.KSerializer
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.infra.aws.agenttools.ValidateQuestionStructureLambda
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val DIGEST = QuestionDigest("a".repeat(64))

class ValidateQuestionStructureHandlerTest {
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

    private fun option(id: String, text: String, correct: Boolean) = QuestionOption(id, text, correct)

    private fun question(options: List<QuestionOption>, stem: String = "Which is a storage service?") =
        QuestionUnderReview(stem = stem, options = options, format = QuestionFormat.MULTIPLE_CHOICE)

    private fun handlerHolding(question: QuestionUnderReview) =
        ValidateQuestionStructureHandler(FakeOriginals.holding(question))

    private val byId = mapOf<String, Any?>("inspectionId" to INSPECTION_ID)

    @Test
    fun `valid stored question returns SUCCEEDED and valid true`() {
        val result = handlerHolding(question(listOf(option("A", "S3", true), option("B", "EC2", false)))).handle(byId)
        assertEquals("SUCCEEDED", result["status"])
        val data = result["data"] as Map<*, *>
        assertEquals(true, data["valid"])
        assertEquals(emptyList<Any?>(), data["violations"])
    }

    @Test
    fun `structurally invalid stored question returns every violation`() {
        // Blank stem, two correct options on MULTIPLE_CHOICE, duplicate option text.
        val result = handlerHolding(
            question(listOf(option("A", "same", true), option("B", "same", true)), stem = " "),
        ).handle(byId)
        assertEquals("SUCCEEDED", result["status"])
        val data = result["data"] as Map<*, *>
        assertEquals(false, data["valid"])
        val codes = (data["violations"] as List<*>).map { (it as Map<*, *>)["code"] }
        assertTrue(
            codes.containsAll(listOf("STEM_BLANK", "MULTIPLE_CHOICE_NOT_ONE_CORRECT", "DUPLICATE_OPTION_TEXT")),
            "got $codes",
        )
    }

    @Test
    fun `a question payload sent by the agent is ignored - only the stored original is checked`() {
        val good = question(listOf(option("A", "S3", true), option("B", "EC2", false)))
        val result = handlerHolding(good).handle(
            byId + mapOf("stem" to " ", "format" to "MULTIPLE_CHOICE", "options" to emptyList<Any?>()),
        )
        val data = result["data"] as Map<*, *>
        assertEquals(true, data["valid"], "the agent's blank copy must not be validated instead of the original")
        assertEquals(QuestionDigest.of(good).value, data["digest"])
    }

    @Test
    fun `malformed ids fail with INVALID_ARGUMENTS before any store read`() {
        val store = FakeOriginals.holding(question(listOf(option("A", "S3", true), option("B", "EC2", false))))
        val handler = ValidateQuestionStructureHandler(store)
        val malformed = listOf(
            emptyMap(),
            mapOf("inspectionId" to 5),
            mapOf("inspectionId" to "short"),
            mapOf("inspectionId" to "A".repeat(22) + "#x"),
            mapOf("inspectionId" to "A".repeat(22) + "/x"),
            mapOf("inspectionId" to "A".repeat(65)),
        )
        malformed.forEach {
            assertEquals(mapOf("status" to "FAILED", "reason" to "INVALID_ARGUMENTS"), handler.handle(it))
        }
        assertEquals(0, store.reads)
    }

    @Test
    fun `an unknown inspection is the fixed NOT_FOUND failure`() {
        val handler = ValidateQuestionStructureHandler(FakeOriginals())
        assertEquals(
            mapOf("status" to "FAILED", "reason" to "NOT_FOUND"),
            handler.handle(mapOf("inspectionId" to "B".repeat(22))),
        )
    }

    @Test
    fun `execute exception becomes fixed INTERNAL failure without exception text`() {
        val secret = "SECRET-STEM-9f2c"
        val throwing = object : ToolHandler<ValidateQuestionStructureInput, ValidateQuestionStructureOutput>(
            ToolName.VALIDATE_QUESTION_STRUCTURE,
            ValidateQuestionStructureInput.serializer(),
            ValidateQuestionStructureOutput.serializer(),
        ) {
            override fun execute(args: ValidateQuestionStructureInput): ToolResponse<ValidateQuestionStructureOutput> =
                error(secret)
        }
        val result = throwing.handle(byId)
        assertEquals(mapOf("status" to "FAILED", "reason" to "INTERNAL"), result)
        assertFalse(appender.list.joinToString { it.formattedMessage + it.throwableProxy }.contains(secret))
    }

    @Test
    fun `unencodable result becomes fixed INTERNAL failure`() {
        val broken = object : ToolHandler<ValidateQuestionStructureInput, ValidateQuestionStructureOutput>(
            ToolName.VALIDATE_QUESTION_STRUCTURE,
            ValidateQuestionStructureInput.serializer(),
            object : KSerializer<ValidateQuestionStructureOutput> by ValidateQuestionStructureOutput.serializer() {
                override fun serialize(encoder: kotlinx.serialization.encoding.Encoder, value: ValidateQuestionStructureOutput) =
                    error("encode boom")
            },
        ) {
            override fun execute(args: ValidateQuestionStructureInput): ToolResponse<ValidateQuestionStructureOutput> =
                ToolResponse.Succeeded(ValidateQuestionStructureOutput(true, emptyList(), DIGEST))
        }
        assertEquals(mapOf("status" to "FAILED", "reason" to "INTERNAL"), broken.handle(byId))
    }

    @Test
    fun `logs never contain the stored question content`() {
        val stemSentinel = "STEM-SENTINEL-71ab"
        val textSentinel = "TEXT-SENTINEL-55cd"
        handlerHolding(
            question(listOf(option("A", textSentinel, true), option("B", textSentinel, false)), stem = stemSentinel),
        ).handle(byId)
        ValidateQuestionStructureHandler(FakeOriginals()).handle(mapOf("inspectionId" to "short"))
        val logged = appender.list.joinToString("\n") { it.formattedMessage }
        assertTrue(logged.contains("tool=VALIDATE_QUESTION_STRUCTURE"))
        assertFalse(logged.contains(stemSentinel))
        assertFalse(logged.contains(textSentinel))
    }

    @Test
    fun `lambda entry point delegates, and construction and priming never read the store`() {
        val store = FakeOriginals.holding(question(listOf(option("A", "S3", true), option("B", "EC2", false))))
        val lambda = ValidateQuestionStructureLambda(store)
        assertEquals(0, store.reads, "construction must not read the store")
        val result = lambda.handleRequest(byId, io.mockk.mockk(relaxed = true))
        assertEquals("SUCCEEDED", result["status"])
        assertEquals(1, store.reads)
    }

    @Test
    fun `valid and invalid results carry the digest of the stored original`() {
        val valid = question(listOf(option("A", "S3", true), option("B", "EC2", false)))
        assertEquals(
            QuestionDigest.of(valid).value,
            (handlerHolding(valid).handle(byId)["data"] as Map<*, *>)["digest"],
        )
        val invalid = handlerHolding(question(listOf(option("A", "x", true), option("B", "x", true)))).handle(byId)["data"] as Map<*, *>
        assertEquals(false, invalid["valid"])
        assertEquals(64, (invalid["digest"] as String).length)
    }

    @Test
    fun `no tool output DTO declares a Map, JsonElement or Throwable field`() {
        val outputs = listOf(
            ValidateQuestionStructureOutput::class, ReviewQuestionOutput::class, StructuralViolationDto::class,
        )
        val banned = listOf(Map::class.java, kotlinx.serialization.json.JsonElement::class.java, Throwable::class.java)
        outputs.forEach { type ->
            type.java.declaredFields.forEach { field ->
                assertFalse(banned.any { it.isAssignableFrom(field.type) }, "${type.simpleName}.${field.name}")
            }
        }
    }
}
