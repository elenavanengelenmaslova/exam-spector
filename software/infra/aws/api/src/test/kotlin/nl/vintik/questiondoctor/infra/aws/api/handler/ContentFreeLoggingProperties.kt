package nl.vintik.questiondoctor.infra.aws.api.handler

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.serialization.json.Json
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.questiondoctor.application.port.AiReviewPort
import nl.vintik.questiondoctor.application.usecase.ReviewQuestionUseCase
import nl.vintik.questiondoctor.domain.model.Assessment
import nl.vintik.questiondoctor.domain.model.EvidenceBasis
import nl.vintik.questiondoctor.domain.model.QuestionUnderReview
import nl.vintik.questiondoctor.domain.model.ReviewDimension
import nl.vintik.questiondoctor.domain.model.Suggestion
import nl.vintik.questiondoctor.domain.model.Verdict
import nl.vintik.questiondoctor.infra.aws.api.dto.AnswerOptionDto
import nl.vintik.questiondoctor.infra.aws.api.dto.ExamContextDto
import nl.vintik.questiondoctor.infra.aws.api.dto.QuestionFormatDto
import nl.vintik.questiondoctor.infra.aws.api.dto.ReviewRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.slf4j.LoggerFactory

/**
 * Property test for [ReviewHandler] content-free logging (design Property 18).
 *
 * Feature: submit-question-for-review, Property 18: Logs never contain payload content. For any
 * request the handler processes — both the valid success path (mocked [AiReviewPort] => `200`) and an
 * internal-fault path ([AiReviewPort] throws => `500`) — the captured log output must NOT contain any
 * of the request's payload content: the stem text, any option id / text / explanation, any exam-context
 * field (exam name, exam code, objective, style guidelines), or any reference-material entry.
 *
 * Each payload field carries a distinctive unique sentinel token (a UUID-like random string) that
 * could not plausibly appear in a content-free log line, so a single sentinel substring hit proves a
 * leak. The thrown fault's message also carries the stem sentinel to prove even the generic fault log
 * never echoes caller content (R11.2 together with R9.3).
 *
 * Capture: kotlin-logging routes through SLF4J, bound to Logback on the test classpath (slf4j-simple is
 * evicted — see build.gradle.kts). A [ListAppender] is attached to the `nl.vintik.questiondoctor`
 * logger — the production base package — so it records every event emitted by the handler and anything
 * on the production request path (use case, adapters), while excluding test-scaffolding chatter from
 * other packages (notably MockK's own `io.mockk` DSL logging, which echoes the mocked arguments —
 * including the sentinels — and is not part of the subject under test). The [AiReviewPort] is a MockK
 * mock bound through Koin, so Bedrock is never called (see testing-and-evals steering).
 *
 * Validates: Requirements 11.2
 */
class ContentFreeLoggingProperties {

    @AfterEach
    fun tearDown() {
        // Koin is global process state shared with other tests — always leave a clean slate.
        if (GlobalContext.getOrNull() != null) {
            stopKoin()
        }
    }

    @Property(tries = 200)
    fun `the success path never logs any payload content`(
        @ForAll("payloads") payload: SentinelPayload,
    ) {
        val port = mockk<AiReviewPort>()
        // Return a benign, content-free assessment for every requested dimension so the use case
        // completes and the handler reaches its completion log (dimensions + verdicts).
        coEvery { port.assess(any<ReviewDimension>(), any<QuestionUnderReview>()) } answers {
            benignAssessment(firstArg())
        }
        startKoinWith(port)

        val appender = attachProductionAppender()
        try {
            val handler = ReviewHandler()
            handler.handleRequest(payload.toRequestEvent(), lambdaContext())
            assertNoSentinelsLogged(appender, payload)
        } finally {
            detachProductionAppender(appender)
            clearMocks(port)
        }
    }

    @Property(tries = 200)
    fun `the internal-fault path never logs any payload content`(
        @ForAll("payloads") payload: SentinelPayload,
    ) {
        val port = mockk<AiReviewPort>()
        // Throw with a message that itself embeds the stem sentinel: even the fault log must not echo
        // caller content. The handler logs the throwable, so a naive logger would leak it here.
        coEvery { port.assess(any<ReviewDimension>(), any<QuestionUnderReview>()) } throws
            IllegalStateException("review backend failed near ${payload.stemSentinel}")
        startKoinWith(port)

        val appender = attachProductionAppender()
        try {
            val handler = ReviewHandler()
            handler.handleRequest(payload.toRequestEvent(), lambdaContext())
            assertNoSentinelsLogged(appender, payload)
        } finally {
            detachProductionAppender(appender)
            clearMocks(port)
        }
    }

    // ---- Assertions ---------------------------------------------------------------------------

    private fun assertNoSentinelsLogged(appender: ListAppender<ILoggingEvent>, payload: SentinelPayload) {
        // Flatten every captured event (formatted message + any throwable message/stack) into one blob.
        val captured = appender.list.joinToString("\n") { event ->
            buildString {
                append(event.formattedMessage)
                var throwable = event.throwableProxy
                while (throwable != null) {
                    append('\n').append(throwable.className).append(": ").append(throwable.message)
                    throwable.stackTraceElementProxyArray?.forEach { frame ->
                        append('\n').append(frame.steAsString)
                    }
                    throwable = throwable.cause
                }
            }
        }

        assertTrue(appender.list.isNotEmpty(), "the handler must emit at least one log event to assess")
        payload.sentinels.forEach { (field, sentinel) ->
            assertFalse(
                captured.contains(sentinel),
                "log output must not contain the $field payload content (sentinel \"$sentinel\"), " +
                    "captured:\n$captured",
            )
        }
    }

    // ---- Koin + logging lifecycle -------------------------------------------------------------

    private fun startKoinWith(port: AiReviewPort) {
        // jqwik reuses the instance across tries while @AfterEach runs only once per @Property, so the
        // Koin global context may still be up from the previous try — reset it before each start.
        if (GlobalContext.getOrNull() != null) {
            stopKoin()
        }
        // Start Koin ourselves BEFORE constructing the handler so KoinBootstrap.init() is a no-op and
        // reviewModule/BedrockReviewAdapter are never wired; the use case resolves against the mock.
        startKoin {
            modules(
                module {
                    single<AiReviewPort> { port }
                    single { ReviewQuestionUseCase(aiReview = get()) }
                },
            )
        }
    }

    private fun attachProductionAppender(): ListAppender<ILoggingEvent> {
        val productionLogger = LoggerFactory.getLogger(PRODUCTION_LOGGER_PREFIX) as Logger
        // Capture everything the production path might emit (INFO completion logs, ERROR fault logs,
        // and anything lower) while scoping to our own packages so test-framework chatter is excluded.
        productionLogger.level = Level.TRACE
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        productionLogger.addAppender(appender)
        return appender
    }

    private fun detachProductionAppender(appender: ListAppender<ILoggingEvent>) {
        val productionLogger = LoggerFactory.getLogger(PRODUCTION_LOGGER_PREFIX) as Logger
        productionLogger.detachAppender(appender)
        appender.stop()
    }

    private fun SentinelPayload.toRequestEvent(): APIGatewayProxyRequestEvent {
        val options = listOf(
            AnswerOptionDto(
                id = optionIdSentinel,
                text = optionTextSentinel,
                isCorrect = true,
                explanation = explanationSentinel,
            ),
            AnswerOptionDto(id = "opt-b", text = "a plausible distractor", isCorrect = false),
        )
        val request = ReviewRequest(
            stem = stemSentinel,
            options = options,
            format = QuestionFormatDto.SINGLE_ANSWER.name,
            examContext = ExamContextDto(
                examName = examNameSentinel,
                examCode = examCodeSentinel,
                targetDifficulty = null,
                objective = objectiveSentinel,
                styleGuidelines = styleSentinel,
                referenceMaterial = listOf(referenceSentinel),
            ),
        )
        return APIGatewayProxyRequestEvent()
            .withHeaders(mapOf("Content-Type" to "application/json"))
            .withBody(Json.encodeToString(ReviewRequest.serializer(), request))
    }

    private fun lambdaContext(): Context = mockk(relaxed = true)

    private fun benignAssessment(dimension: ReviewDimension): Assessment =
        Assessment(
            dimension = dimension,
            verdict = Verdict.PASS,
            explanation = "content-free assessment", // never derived from caller input
            suggestions = listOf(Suggestion("a generic suggestion")),
            evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE,
            confidence = 0.4,
        )

    // ---- Payload + generators -----------------------------------------------------------------

    /**
     * A valid request whose every payload field holds a distinct sentinel token. The sentinels are the
     * only strings that may ever leak into logs; a content-free handler logs none of them.
     */
    data class SentinelPayload(
        val stemSentinel: String,
        val optionIdSentinel: String,
        val optionTextSentinel: String,
        val explanationSentinel: String,
        val examNameSentinel: String,
        val examCodeSentinel: String,
        val objectiveSentinel: String,
        val styleSentinel: String,
        val referenceSentinel: String,
    ) {
        /** Field-name => sentinel, for precise leak attribution in the failure message. */
        val sentinels: Map<String, String>
            get() = mapOf(
                "stem" to stemSentinel,
                "option-id" to optionIdSentinel,
                "option-text" to optionTextSentinel,
                "option-explanation" to explanationSentinel,
                "exam-name" to examNameSentinel,
                "exam-code" to examCodeSentinel,
                "objective" to objectiveSentinel,
                "style-guidelines" to styleSentinel,
                "reference-material" to referenceSentinel,
            )
    }

    @Provide
    fun payloads(): Arbitrary<SentinelPayload> {
        // jqwik's Combinators.combine tops out at 8 arbitraries; the payload has 9 sentinel fields, so
        // build the question half (5) and exam-context half (4) separately and zip them together.
        val questionFields: Arbitrary<List<String>> =
            Combinators.combine(
                sentinel("stem"),
                sentinel("optid"),
                sentinel("otext"),
                sentinel("expl"),
            ).`as` { stem, optId, optText, expl -> listOf(stem, optId, optText, expl) }

        val examFields: Arbitrary<List<String>> =
            Combinators.combine(
                sentinel("ename"),
                sentinel("ecode"),
                sentinel("obj"),
                sentinel("style"),
                sentinel("ref"),
            ).`as` { ename, ecode, obj, style, ref -> listOf(ename, ecode, obj, style, ref) }

        return Combinators.combine(questionFields, examFields).`as` { question, exam ->
            SentinelPayload(
                stemSentinel = question[0],
                optionIdSentinel = question[1],
                optionTextSentinel = question[2],
                explanationSentinel = question[3],
                examNameSentinel = exam[0],
                examCodeSentinel = exam[1],
                objectiveSentinel = exam[2],
                styleSentinel = exam[3],
                referenceSentinel = exam[4],
            )
        }
    }

    /**
     * A distinctive, unique sentinel: a fixed prefix plus a random lowercase-hex-like tail, so each
     * generated token is near-certainly unique and could not coincide with content-free log text.
     */
    private fun sentinel(label: String): Arbitrary<String> =
        Arbitraries.strings()
            .withCharRange('a', 'f')
            .numeric()
            .ofMinLength(SENTINEL_TAIL_LENGTH)
            .ofMaxLength(SENTINEL_TAIL_LENGTH)
            .map { tail -> "SENTINEL-$label-$tail" }

    private companion object {
        const val SENTINEL_TAIL_LENGTH = 24

        /**
         * The production base package. Attaching the capture appender here records every log event
         * from the handler and the rest of the production request path, while excluding test-framework
         * loggers (e.g. MockK's `io.mockk`) whose own diagnostics echo the mocked arguments.
         */
        const val PRODUCTION_LOGGER_PREFIX = "nl.vintik.questiondoctor"
    }
}
