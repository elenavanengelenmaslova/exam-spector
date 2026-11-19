package nl.vintik.questiondoctor.infra.aws.review

import aws.sdk.kotlin.services.bedrockruntime.BedrockRuntimeClient
import aws.sdk.kotlin.services.bedrockruntime.model.ContentBlock
import aws.sdk.kotlin.services.bedrockruntime.model.ConversationRole
import aws.sdk.kotlin.services.bedrockruntime.model.ConverseOutput
import aws.sdk.kotlin.services.bedrockruntime.model.ConverseRequest
import aws.sdk.kotlin.services.bedrockruntime.model.ConverseResponse
import aws.sdk.kotlin.services.bedrockruntime.model.Message
import aws.sdk.kotlin.services.bedrockruntime.model.StopReason
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.runBlocking
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.questiondoctor.domain.model.DifficultyLevel
import nl.vintik.questiondoctor.domain.model.ExamContext
import nl.vintik.questiondoctor.domain.model.QuestionFormat
import nl.vintik.questiondoctor.domain.model.QuestionOption
import nl.vintik.questiondoctor.domain.model.QuestionUnderReview
import nl.vintik.questiondoctor.domain.model.ReviewDimension
import nl.vintik.questiondoctor.infra.aws.core.config.ReviewTuning
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Property 14 for [BedrockReviewAdapter.assess]: **full prompt rendering precedes invocation**
 * (see the design doc, section 4; Req 2.10/2.11).
 *
 * The adapter must never hand Bedrock an unrendered or partially-rendered prompt. A
 * [PromptBuilderService.RenderedPrompt] is produced first, and only a fully-resolved prompt — both the
 * system and user text non-blank and free of any raw `{{PLACEHOLDER}}` marker — is ever carried into a
 * Converse call.
 *
 * ## Strategy
 *
 * The adapter is built exactly as production does: a **real** [PromptBuilderService] and
 * [OutputSchemaValidator], a real [ReviewTuning] with a generous [ReviewTuning.maxInputChars] (so the
 * input cap never short-circuits), `aiReviewEnabled = true`, and a **faked** [BedrockRuntimeClient].
 * Bedrock is therefore never really called (see the testing-and-evals steering).
 *
 * The faked client's `converse` stub **captures the [ConverseRequest]** via a MockK [slot] and returns
 * a valid per-dimension [DimensionResponse] JSON so the whole pipeline completes on the first attempt
 * (no self-correction, no fail-safe). After [assess] returns, the captured request is inspected:
 *
 *  - the request was captured at all — i.e. Converse *was* invoked (the kill switch is on and the
 *    input cap holds), so the rendering-before-invocation precondition is actually exercised and the
 *    property is not vacuously true;
 *  - the **system** content (every `SystemContentBlock.Text`) is non-blank and contains no raw `{{`;
 *  - the **user** message content (every user-role `ContentBlock.Text`) is non-blank and has no `{{`.
 *
 * Generated questions span both formats and the full dimension set, with and without an [ExamContext]
 * carrying any mix of optional fields, so the guarantee is asserted across a structurally-varied input
 * space rather than one shape. Generated text is constrained to alphanumeric/space content so the
 * question itself never injects a spurious `{{` — the property isolates the template's own placeholders
 * being fully resolved, not echoed caller content.
 *
 * [assess] is a `suspend` function, so each case runs inside [runBlocking].
 *
 * Validates: Requirements 2.10, 2.11
 */
class FullRenderingPrecedesInvocationPropertyTest {

    @Property(tries = 200)
    fun `a fully rendered prompt with no raw placeholders precedes every Bedrock invocation`(
        @ForAll("dimensions") dimension: ReviewDimension,
        @ForAll("questions") question: QuestionUnderReview,
    ) {
        val requestSlot = slot<ConverseRequest>()
        val client = mockk<BedrockRuntimeClient> {
            coEvery { converse(capture(requestSlot)) } returns responseFor(dimension)
        }

        val adapter = BedrockReviewAdapter(
            promptBuilder = PromptBuilderService(maxReferenceEntries = MAX_REFERENCE_ENTRIES),
            client = client,
            modelId = MODEL_ID,
            tuning = tuning,
            aiReviewEnabled = true,
            outputValidator = OutputSchemaValidator(maxOutputChars = MAX_OUTPUT_CHARS),
        )

        runBlocking { adapter.assess(dimension, question) }

        // Converse was actually invoked (kill switch on, input cap holds), so the rendering-precedes-
        // invocation precondition is genuinely exercised rather than vacuously satisfied.
        assertTrue(
            requestSlot.isCaptured,
            "Converse must be invoked for $dimension so the rendering precondition is exercised",
        )

        val request = requestSlot.captured
        val systemText = request.systemText()
        val userText = request.userText()

        assertTrue(
            systemText.isNotBlank(),
            "the system prompt must be non-blank when Converse is invoked for $dimension",
        )
        assertTrue(
            userText.isNotBlank(),
            "the user prompt must be non-blank when Converse is invoked for $dimension",
        )
        assertFalse(
            systemText.contains(RAW_PLACEHOLDER_MARKER),
            "the system prompt must contain no unresolved \"$RAW_PLACEHOLDER_MARKER\" marker for $dimension",
        )
        assertFalse(
            userText.contains(RAW_PLACEHOLDER_MARKER),
            "the user prompt must contain no unresolved \"$RAW_PLACEHOLDER_MARKER\" marker for $dimension",
        )
    }

    /** Concatenate every `SystemContentBlock.Text` fragment in the request's system prompt. */
    private fun ConverseRequest.systemText(): String =
        system.orEmpty().joinToString(separator = "\n") { it.asTextOrNull().orEmpty() }

    /** Concatenate every user-role `Message`'s `ContentBlock.Text` fragments. */
    private fun ConverseRequest.userText(): String =
        messages.orEmpty()
            .filter { it.role == ConversationRole.User }
            .flatMap { it.content }
            .joinToString(separator = "\n") { it.asTextOrNull().orEmpty() }

    @Provide
    fun dimensions(): Arbitrary<ReviewDimension> =
        Arbitraries.of(*ReviewDimension.entries.toTypedArray())

    /**
     * Structurally-varied questions spanning both formats, with and without an [ExamContext]. Stems and
     * context text are alphanumeric/space (never containing braces) so the question never injects a
     * spurious `{{`; the property then isolates template-placeholder resolution.
     */
    @Provide
    fun questions(): Arbitrary<QuestionUnderReview> {
        val formats = Arbitraries.of(*QuestionFormat.entries.toTypedArray())
        val stems = safeText(min = 1, max = 120)
        return Combinators.combine(formats, stems, options(), examContexts())
            .`as` { format, stem, options, context ->
                QuestionUnderReview(
                    stem = stem,
                    options = options,
                    format = format,
                    examContext = context,
                )
            }
    }

    /** Two-to-five well-formed options; which are correct is irrelevant to this property. */
    private fun options(): Arbitrary<List<QuestionOption>> =
        Arbitraries.integers().between(2, 5).map { count ->
            (0 until count).map { index ->
                QuestionOption(
                    id = "opt-${index + 1}",
                    text = "option ${index + 1}",
                    isCorrect = index == 0,
                    explanation = if (index == 0) "because it is correct" else null,
                )
            }
        }

    /** Either no context, or a context carrying any mix of the optional fields (brace-free text). */
    private fun examContexts(): Arbitrary<ExamContext?> {
        val present: Arbitrary<ExamContext?> = Combinators.combine(
            safeText(min = 0, max = 30),
            safeText(min = 0, max = 10),
            Arbitraries.of(*DifficultyLevel.entries.toTypedArray()).injectNull(0.5),
            safeText(min = 0, max = 40),
            safeText(min = 0, max = 40),
            safeText(min = 0, max = 30).list().ofMaxSize(4),
        ).`as` { name, code, difficulty, objective, style, refs ->
            ExamContext(
                examName = name.ifBlank { null },
                examCode = code.ifBlank { null },
                targetDifficulty = difficulty,
                objective = objective.ifBlank { null },
                styleGuidelines = style.ifBlank { null },
                referenceMaterial = refs.filter { it.isNotBlank() },
            )
        }
        return Arbitraries.oneOf(present, Arbitraries.just(null))
    }

    /** Alphanumeric + space text; never contains `{`/`}`, so it cannot inject a spurious placeholder. */
    private fun safeText(min: Int, max: Int): Arbitrary<String> =
        Arbitraries.strings()
            .withCharRange('a', 'z')
            .withCharRange('A', 'Z')
            .withCharRange('0', '9')
            .withChars(' ')
            .ofMinLength(min)
            .ofMaxLength(max)

    private companion object {
        const val MODEL_ID = "anthropic.claude-test"
        const val MAX_REFERENCE_ENTRIES = 20
        const val MAX_OUTPUT_CHARS = 10_000
        const val RAW_PLACEHOLDER_MARKER = "{{"

        /** Generous input cap so the size guard never short-circuits before invocation. */
        val tuning = ReviewTuning(
            maxRetries = 1,
            temperature = 0.2f,
            maxTokens = 1024,
            maxInputChars = 1_000_000,
            maxOutputChars = MAX_OUTPUT_CHARS,
            maxReferenceEntries = MAX_REFERENCE_ENTRIES,
        )

        /**
         * A schema-valid [DimensionResponse] JSON for [dimension] wrapped in a well-formed Converse
         * response, so the adapter's first attempt validates `Ok` and the pipeline completes with one
         * invocation. Difficulty requires a `depthOfKnowledge`; every other dimension must omit it.
         */
        fun responseFor(dimension: ReviewDimension): ConverseResponse {
            val body = buildString {
                append("{")
                append("\"dimension\":\"").append(dimension.name).append("\",")
                if (dimension == ReviewDimension.DIFFICULTY_APPROPRIATENESS) {
                    append("\"verdict\":\"APPROPRIATE\",")
                    append("\"explanation\":\"ok\",")
                    append("\"evidenceBasis\":\"MODEL_KNOWLEDGE\",")
                    append("\"depthOfKnowledge\":\"RECALL\"")
                } else {
                    append("\"verdict\":\"PASS\",")
                    append("\"explanation\":\"ok\",")
                    append("\"evidenceBasis\":\"MODEL_KNOWLEDGE\"")
                }
                append("}")
            }
            return ConverseResponse {
                stopReason = StopReason.EndTurn
                output = ConverseOutput.Message(
                    Message {
                        role = ConversationRole.Assistant
                        content = listOf(ContentBlock.Text(body))
                    },
                )
            }
        }
    }
}
