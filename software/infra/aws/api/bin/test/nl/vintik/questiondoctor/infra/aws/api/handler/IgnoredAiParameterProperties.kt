package nl.vintik.questiondoctor.infra.aws.api.handler

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.slot
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Assume
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.lifecycle.AfterTry
import net.jqwik.api.lifecycle.BeforeTry
import nl.vintik.questiondoctor.application.port.AiReviewPort
import nl.vintik.questiondoctor.application.usecase.ReviewQuestionUseCase
import nl.vintik.questiondoctor.domain.model.Assessment
import nl.vintik.questiondoctor.domain.model.EvidenceBasis
import nl.vintik.questiondoctor.domain.model.QuestionUnderReview
import nl.vintik.questiondoctor.domain.model.ReviewDimension
import nl.vintik.questiondoctor.domain.model.Verdict
import nl.vintik.questiondoctor.infra.aws.api.dto.QuestionFormatDto
import nl.vintik.questiondoctor.infra.aws.core.config.KillSwitchGate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

/**
 * Property test for [ReviewHandler] — design Property 19: caller-supplied AI parameters are never
 * honoured or echoed.
 *
 * Feature: submit-question-for-review. The server owns all AI parameters (model id, token limits,
 * prompt text, temperature, active dimensions); the caller supplies only the question and optional
 * exam context (R11.5). The handler parses with the shared `reviewJson` (`ignoreUnknownKeys = true`),
 * so any caller-supplied extra JSON key is dropped on parse and never reaches the DTO, the domain
 * model, the use case, or the response.
 *
 * For any valid request augmented with generated extra top-level and nested JSON keys that attempt to
 * set AI parameters (model id, token limits, prompt text, temperature, active dimensions) using
 * distinctive sentinel values, the handler:
 *
 * - (a) still succeeds `200` with the same report it would produce without those keys,
 * - (b) returns a response body containing none of the injected sentinel keys or values, and
 * - (c) invokes the use case / [AiReviewPort] with a domain [QuestionUnderReview] that carries none of
 *   those injected values anywhere in its fields.
 *
 * No Bedrock call ever happens: the [AiReviewPort] is a MockK mock bound into the Koin graph before the
 * handler is constructed (so `KoinBootstrap.init()` is a no-op and the real Bedrock adapter is never
 * built). The mock captures the [QuestionUnderReview] it is handed, which is how (c) is checked.
 *
 * Validates: Requirements 11.5
 */
class IgnoredAiParameterProperties {

    private val context: Context = mockk(relaxed = true)

    private lateinit var aiReview: AiReviewPort
    private lateinit var capturedQuestions: MutableList<QuestionUnderReview>
    private lateinit var handler: ReviewHandler

    /**
     * Each try starts a fresh Koin graph binding a fresh mocked [AiReviewPort] and constructs the
     * handler against it. The mock returns a fixed, harmless assessment for any dimension and captures
     * every [QuestionUnderReview] it receives so the test can assert the domain model carries none of
     * the injected values. Because Koin is already started, the handler's `KoinBootstrap.init()` is a
     * no-op and the real Bedrock adapter is never wired.
     */
    @BeforeTry
    fun setUp() {
        if (GlobalContext.getOrNull() != null) {
            stopKoin()
        }
        capturedQuestions = mutableListOf()
        aiReview = mockk()
        val questionSlot = slot<QuestionUnderReview>()
        coEvery {
            aiReview.assess(any<ReviewDimension>(), capture(questionSlot))
        } answers {
            capturedQuestions += questionSlot.captured
            Assessment(
                dimension = firstArg<ReviewDimension>(),
                verdict = Verdict.PASS,
                explanation = "stub",
                evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE,
            )
        }
        startKoin {
            modules(
                module {
                    single { aiReview }
                    single { ReviewQuestionUseCase(aiReview = get()) }
                },
            )
        }
        handler = ReviewHandler()
    }

    @AfterTry
    fun tearDown() {
        if (GlobalContext.getOrNull() != null) {
            stopKoin()
        }
    }

    /**
     * For a valid request augmented with injected AI-parameter keys (top-level and nested) carrying
     * distinctive sentinel values: the handler succeeds `200`, neither the injected keys nor their
     * sentinel values appear in the response body, and the domain [QuestionUnderReview] handed to the
     * review port carries none of those values.
     *
     * The `assumeThat(AI review enabled)` precondition keeps the test honest if the build environment
     * ever sets `AI_REVIEW_ENABLED` to a disabling value — in the normal build it is absent, so the
     * gate is enabled and the request reaches the full pipeline rather than short-circuiting at `503`.
     */
    @Property(tries = 200)
    fun `injected AI parameters are dropped on parse and never honoured or echoed`(
        @ForAll("validQuestions") question: ValidQuestion,
        @ForAll("injections") injections: List<Injection>,
    ) {
        Assume.that(KillSwitchGate.aiReviewEnabled())

        val body = question.toJsonWithInjections(injections)
        val response = handler.handleRequest(jsonEvent(body), context)

        // (a) The request still succeeds — unknown keys are dropped, not rejected.
        assertEquals(
            200,
            response.statusCode,
            "injected unknown AI-parameter keys must be dropped on parse, not cause a failure",
        )

        // (b) The response echoes none of the injected keys or sentinel values.
        val responseBody = response.body.orEmpty()
        injections.forEach { injection ->
            assertFalse(
                responseBody.contains(injection.key),
                "the response must not echo the injected key \"${injection.key}\", was: $responseBody",
            )
            assertFalse(
                responseBody.contains(injection.sentinelValue),
                "the response must not echo the injected value \"${injection.sentinelValue}\", " +
                    "was: $responseBody",
            )
        }

        // (c) The domain question handed to the review port carries none of the injected values.
        assertTrue(capturedQuestions.isNotEmpty(), "the review port must have been invoked")
        capturedQuestions.forEach { captured ->
            val serialized = captured.toString()
            injections.forEach { injection ->
                assertFalse(
                    serialized.contains(injection.key),
                    "the domain question must not carry the injected key \"${injection.key}\", " +
                        "was: $serialized",
                )
                assertFalse(
                    serialized.contains(injection.sentinelValue),
                    "the domain question must not carry the injected value " +
                        "\"${injection.sentinelValue}\", was: $serialized",
                )
            }
        }
    }

    // ---- Event construction -------------------------------------------------------------------

    /** A well-formed `application/json` POST event carrying the raw JSON [body]. */
    private fun jsonEvent(body: String): APIGatewayProxyRequestEvent =
        APIGatewayProxyRequestEvent()
            .withHeaders(mapOf("Content-Type" to "application/json"))
            .withBody(body)

    // ---- Request construction -----------------------------------------------------------------

    /**
     * Builds the request as a raw JSON object so arbitrary extra keys can be injected at the top level,
     * inside the first option object, and inside the (always-present) `examContext` object. Only the
     * contractual keys are decodable by [nl.vintik.questiondoctor.infra.aws.api.dto.ReviewRequest]; the
     * injected keys must be dropped by `ignoreUnknownKeys = true`.
     */
    private fun ValidQuestion.toJsonWithInjections(injections: List<Injection>): String {
        // Partition injections across the three nesting sites so both top-level and nested keys are
        // exercised within a single request.
        val topLevel = injections.filterIndexed { index, _ -> index % 3 == 0 }
        val inOption = injections.filterIndexed { index, _ -> index % 3 == 1 }
        val inExamContext = injections.filterIndexed { index, _ -> index % 3 == 2 }

        val obj = buildJsonObject {
            put("stem", stem)
            put("format", format.name)
            put(
                "options",
                buildJsonArray {
                    options.forEachIndexed { index, option ->
                        add(
                            buildJsonObject {
                                put("id", option.id)
                                put("text", option.text)
                                put("isCorrect", option.isCorrect)
                                // Inject nested keys only into the first option.
                                if (index == 0) inOption.forEach { it.putInto(this) }
                            },
                        )
                    }
                },
            )
            put(
                "examContext",
                buildJsonObject {
                    put("examName", examName)
                    inExamContext.forEach { it.putInto(this) }
                },
            )
            topLevel.forEach { it.putInto(this) }
        }
        return obj.toString()
    }

    // ---- Generators ---------------------------------------------------------------------------

    /** A minimal valid question: recognised format, in-bounds stem/options, one exam-context field. */
    data class ValidQuestion(
        val stem: String,
        val format: QuestionFormatDto,
        val options: List<ValidOption>,
        val examName: String,
    )

    data class ValidOption(val id: String, val text: String, val isCorrect: Boolean)

    /**
     * An attempt to set a server-owned AI parameter via an unknown JSON key, paired with a distinctive
     * sentinel value that must appear nowhere in the response or the domain model. The sentinel carries
     * a per-injection nonce so it cannot coincide with contractual content.
     */
    data class Injection(val key: String, val sentinelValue: String) {
        fun putInto(builder: JsonObjectBuilder) {
            builder.put(key, JsonPrimitive(sentinelValue))
        }
    }

    @Provide
    fun validQuestions(): Arbitrary<ValidQuestion> =
        Arbitraries.of(*QuestionFormatDto.entries.toTypedArray()).flatMap { format ->
            Combinators.combine(
                boundedText(1, 200),
                Arbitraries.integers().between(3, 10),
                boundedText(1, 100),
            ).`as` { stem, optionCount, examName ->
                val correctCount = when (format) {
                    QuestionFormatDto.SINGLE_ANSWER -> 1
                    QuestionFormatDto.MULTIPLE_ANSWER -> 2
                }
                val options = (0 until optionCount).map { index ->
                    ValidOption(
                        id = "opt-$index",
                        text = "Option $index text",
                        isCorrect = index < correctCount,
                    )
                }
                ValidQuestion(stem = stem, format = format, options = options, examName = examName)
            }
        }

    /**
     * A non-empty list of AI-parameter injections. Keys are drawn from the AI parameters the server
     * owns (model id, token limits, prompt text, temperature, active dimensions) plus free-form unknown
     * keys; each sentinel value carries a unique nonce so matching it in the output is unambiguous.
     */
    @Provide
    fun injections(): Arbitrary<List<Injection>> =
        Combinators.combine(injectionKeys(), nonce()).`as` { key, nonce ->
            Injection(key = key, sentinelValue = "$SENTINEL_PREFIX-$key-$nonce")
        }.list().ofMinSize(1).ofMaxSize(6)

    private fun injectionKeys(): Arbitrary<String> {
        val knownAiParameters = Arbitraries.of(
            "model",
            "modelId",
            "temperature",
            "maxTokens",
            "max_tokens",
            "prompt",
            "systemPrompt",
            "dimensions",
            "activeDimensions",
            "topP",
            "anthropicVersion",
        )
        val freeform = Arbitraries.strings()
            .withCharRange('a', 'z')
            .ofMinLength(3)
            .ofMaxLength(20)
            .map { "x_$it" }
        return Arbitraries.oneOf(knownAiParameters, freeform)
    }

    private fun nonce(): Arbitrary<String> =
        Arbitraries.strings().withCharRange('0', '9').ofMinLength(6).ofMaxLength(10)

    /** A trimmed-non-blank base string of [min]..[max] visible lowercase characters. */
    private fun boundedText(min: Int, max: Int): Arbitrary<String> =
        Arbitraries.strings().withCharRange('a', 'z').ofMinLength(min).ofMaxLength(max)

    private companion object {
        /** Prefix shared by every injected sentinel value so none collides with contractual text. */
        const val SENTINEL_PREFIX = "ZZINJECTEDZZ"
    }
}
