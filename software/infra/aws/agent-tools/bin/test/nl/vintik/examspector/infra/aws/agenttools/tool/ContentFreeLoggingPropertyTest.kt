package nl.vintik.examspector.infra.aws.agenttools.tool

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.Tag
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.application.port.ReferenceChunkPort
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.application.port.AiReviewPort
import nl.vintik.examspector.application.usecase.ReviewQuestionUseCase
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.ExamContext
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.Verdict
import org.slf4j.LoggerFactory
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Property 23 (tools part): Logs are content-free.
 *
 * For any generated question, options, explanations, exam context and chunk text, the captured log of the
 * four Tool Lambda handlers contains none of those strings, on the success path and on every failure path
 * (invalid arguments, a throwing review port, a throwing chunk store). Fault messages embed the content, so
 * a handler that logged a message would leak it. Same sentinel approach as the inherited
 * `ContentFreeLoggingProperties`. No AWS, no model.
 *
 * **Validates: Requirements 11.1, 11.2, 11.3, 11.4, 11.7**
 */
@Tag("Property 23")
class ContentFreeLoggingPropertyTest {

    data class Sentinels(val values: Map<String, String>)

    @Provide
    fun sentinels(): Arbitrary<Sentinels> {
        val labels = listOf("stem", "optid", "opttext", "expl", "ename", "ecode", "obj", "style", "ref", "ctext", "csrc")
        return Arbitraries.strings().withCharRange('a', 'f').numeric().ofLength(24).list().ofSize(labels.size)
            .uniqueElements()
            .map { tails -> Sentinels(labels.zip(tails) { l, t -> l to "SENTINEL-$l-$t" }.toMap()) }
    }

    private class EchoingPort(private val fault: String?) : AiReviewPort {
        override suspend fun assess(dimension: ReviewDimension, question: QuestionUnderReview): Assessment {
            if (fault != null) error("review backend failed near $fault")
            return Assessment(
                dimension = dimension,
                verdict = Verdict.PASS,
                explanation = "content-free",
                evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE,
                confidence = 0.5,
            )
        }
    }

    private class Chunks(private val chunk: ReferenceChunk, private val fault: String?) : ReferenceChunkPort {
        override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) = Unit
        override suspend fun chunk(inspectionId: InspectionId, chunkId: ChunkId): ReferenceChunk? {
            if (fault != null) error("store failed near $fault")
            return chunk
        }
    }

    private fun options(v: Map<String, String>): List<Map<String, Any?>> = listOf(
        mapOf("id" to v.getValue("optid"), "text" to v.getValue("opttext"), "isCorrect" to true, "explanation" to v.getValue("expl")),
        mapOf("id" to "b", "text" to "a distractor", "isCorrect" to false, "explanation" to v.getValue("expl")),
    )

    private fun examContext(v: Map<String, String>): Map<String, Any?> = mapOf(
        "examName" to v.getValue("ename"),
        "examCode" to v.getValue("ecode"),
        "objective" to v.getValue("obj"),
        "styleGuidelines" to v.getValue("style"),
        "referenceMaterial" to listOf(v.getValue("ref")),
    )

    @Property(tries = 100)
    fun `no tool handler logs submitted content`(@ForAll("sentinels") sentinels: Sentinels) {
        val v = sentinels.values
        val leak = v.values.joinToString(" ")
        val logger = LoggerFactory.getLogger("nl.vintik.examspector") as Logger
        logger.level = Level.TRACE
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            val question = mapOf("stem" to v.getValue("stem"), "format" to "MULTIPLE_CHOICE", "options" to options(v))
            val revalidate = mapOf("question" to question, "examContext" to examContext(v))
            val validInspection = "A".repeat(32)
            // The review and validate tools load the STORED original: the sentinels live in the store, and the
            // tool event carries only the id (F-006, F-007).
            val storedQuestion = QuestionUnderReview(
                stem = v.getValue("stem"),
                options = listOf(
                    QuestionOption(v.getValue("optid"), v.getValue("opttext"), true, v.getValue("expl")),
                    QuestionOption("b", "a distractor", false, v.getValue("expl")),
                ),
                format = QuestionFormat.MULTIPLE_CHOICE,
                examContext = ExamContext(
                    examName = v.getValue("ename"),
                    examCode = v.getValue("ecode"),
                    objective = v.getValue("obj"),
                    styleGuidelines = v.getValue("style"),
                    referenceMaterial = listOf(v.getValue("ref")),
                ),
            )
            val originals = FakeOriginals.holding(storedQuestion, validInspection)
            val byId = mapOf<String, Any?>("inspectionId" to validInspection)
            val chunk = ReferenceChunk(ChunkId("chunk-1"), v.getValue("ctext"), v.getValue("csrc"))

            for (fault in listOf<String?>(null, leak)) {
                val useCase = ReviewQuestionUseCase(EchoingPort(fault))
                ReviewQuestionHandler(useCase, originals).handle(byId)
                RevalidateCorrectedQuestionHandler(useCase).handle(revalidate)
                FetchReferenceChunkHandler(Chunks(chunk, fault)).handle(
                    mapOf("inspectionId" to validInspection, "chunkId" to "chunk-1"),
                )
            }
            ValidateQuestionStructureHandler(originals).handle(byId)
            // Invalid-argument paths: the undecodable event still carries every sentinel.
            ReviewQuestionHandler(ReviewQuestionUseCase(EchoingPort(null)), originals).handle(byId + ("inspectionId" to leak))
            RevalidateCorrectedQuestionHandler(ReviewQuestionUseCase(EchoingPort(null)))
                .handle(revalidate + ("question" to (question + ("options" to listOf(leak)))))
            ValidateQuestionStructureHandler(originals).handle(byId + ("inspectionId" to leak))
            FetchReferenceChunkHandler(Chunks(chunk, null)).handle(
                mapOf("inspectionId" to leak, "chunkId" to v.getValue("ctext")),
            )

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
            assertTrue(appender.list.isNotEmpty(), "the handlers must emit at least one log event")
            v.forEach { (field, sentinel) ->
                assertFalse(captured.contains(sentinel), "log output must not contain the $field content:\n$captured")
            }
        } finally {
            logger.detachAppender(appender)
            appender.stop()
        }
    }
}
