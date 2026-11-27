package nl.vintik.examspector.infra.aws.agenttools.tool

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import kotlinx.serialization.KSerializer
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.infra.aws.agenttools.ValidateQuestionStructureLambda
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val DIGEST = nl.vintik.examspector.agent.domain.model.QuestionDigest("a".repeat(64))

class ValidateQuestionStructureHandlerTest {
    private val handler = ValidateQuestionStructureHandler()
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

    private fun option(id: String, text: String, correct: Boolean) =
        mapOf("id" to id, "text" to text, "isCorrect" to correct)

    private fun question(options: List<Map<String, Any?>>, stem: String = "Which is a storage service?") =
        mapOf("stem" to stem, "format" to "MULTIPLE_CHOICE", "options" to options)

    @Test
    fun `valid question returns SUCCEEDED and valid true`() {
        val result = handler.handle(
            question(listOf(option("A", "S3", true), option("B", "EC2", false))),
        )
        assertEquals("SUCCEEDED", result["status"])
        val data = result["data"] as Map<*, *>
        assertEquals(true, data["valid"])
        assertEquals(emptyList<Any?>(), data["violations"])
    }

    @Test
    fun `structurally invalid question returns every violation`() {
        // Blank stem, two correct options on MULTIPLE_CHOICE, duplicate option text.
        val result = handler.handle(
            question(listOf(option("A", "same", true), option("B", "same", true)), stem = " "),
        )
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
    fun `malformed arguments fail with INVALID_ARGUMENTS and never reach execute`() {
        var executed = false
        val probe = object : ToolHandler<ValidateQuestionStructureInput, ValidateQuestionStructureOutput>(
            ToolName.VALIDATE_QUESTION_STRUCTURE,
            ValidateQuestionStructureInput.serializer(),
            ValidateQuestionStructureOutput.serializer(),
        ) {
            override fun execute(args: ValidateQuestionStructureInput): ToolResponse<ValidateQuestionStructureOutput> {
                executed = true
                return ToolResponse.Succeeded(ValidateQuestionStructureOutput(true, emptyList(), DIGEST))
            }
        }
        val malformed = listOf(
            emptyMap(),
            mapOf("stem" to "s"),
            question(emptyList()) + ("format" to "NOT_A_FORMAT"),
            mapOf("stem" to 5, "format" to "MULTIPLE_CHOICE", "options" to "nope"),
            question(listOf(mapOf("id" to "A"))),
        )
        malformed.forEach { event ->
            assertEquals(
                mapOf("status" to "FAILED", "reason" to "INVALID_ARGUMENTS"),
                probe.handle(event),
            )
        }
        assertFalse(executed)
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
                error(args.stem)
        }
        val result = throwing.handle(question(listOf(option("A", "x", true)), stem = secret))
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
        val result = broken.handle(question(listOf(option("A", "x", true))))
        assertEquals(mapOf("status" to "FAILED", "reason" to "INTERNAL"), result)
    }

    @Test
    fun `logs never contain question content`() {
        val stemSentinel = "STEM-SENTINEL-71ab"
        val textSentinel = "TEXT-SENTINEL-55cd"
        handler.handle(
            question(
                listOf(option("A", textSentinel, true), option("B", textSentinel, false)),
                stem = stemSentinel,
            ),
        )
        handler.handle(mapOf("stem" to stemSentinel))
        val logged = appender.list.joinToString("\n") { it.formattedMessage }
        assertTrue(logged.contains("tool=VALIDATE_QUESTION_STRUCTURE"))
        assertFalse(logged.contains(stemSentinel))
        assertFalse(logged.contains(textSentinel))
    }

    @Test
    fun `lambda entry point delegates and registers priming in its constructor`() {
        val lambda = ValidateQuestionStructureLambda()
        val result = lambda.handleRequest(
            question(listOf(option("A", "S3", true), option("B", "EC2", false))),
            io.mockk.mockk(relaxed = true),
        )
        assertEquals("SUCCEEDED", result["status"])
    }

    @Test
    fun `valid and invalid results carry the digest of the input question`() {
        val options = listOf(option("A", "S3", true), option("B", "EC2", false))
        val expected = nl.vintik.examspector.agent.domain.model.QuestionDigest.of(
            nl.vintik.examspector.domain.model.QuestionUnderReview(
                stem = "Which is a storage service?",
                options = listOf(
                    nl.vintik.examspector.domain.model.QuestionOption("A", "S3", true),
                    nl.vintik.examspector.domain.model.QuestionOption("B", "EC2", false),
                ),
                format = nl.vintik.examspector.domain.model.QuestionFormat.MULTIPLE_CHOICE,
            ),
        ).value
        assertEquals(expected, (handler.handle(question(options))["data"] as Map<*, *>)["digest"])
        val invalid = handler.handle(question(listOf(option("A", "x", true), option("B", "x", true))))["data"] as Map<*, *>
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
