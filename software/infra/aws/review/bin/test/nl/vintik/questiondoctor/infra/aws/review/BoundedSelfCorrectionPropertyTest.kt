package nl.vintik.questiondoctor.infra.aws.review

import aws.sdk.kotlin.services.bedrockruntime.BedrockRuntimeClient
import aws.sdk.kotlin.services.bedrockruntime.model.ContentBlock
import aws.sdk.kotlin.services.bedrockruntime.model.ConversationRole
import aws.sdk.kotlin.services.bedrockruntime.model.ConverseOutput
import aws.sdk.kotlin.services.bedrockruntime.model.ConverseResponse
import aws.sdk.kotlin.services.bedrockruntime.model.Message
import aws.sdk.kotlin.services.bedrockruntime.model.StopReason
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.constraints.IntRange
import nl.vintik.questiondoctor.domain.model.DifficultyLevel
import nl.vintik.questiondoctor.domain.model.EvidenceBasis
import nl.vintik.questiondoctor.domain.model.ExamContext
import nl.vintik.questiondoctor.domain.model.QuestionFormat
import nl.vintik.questiondoctor.domain.model.QuestionOption
import nl.vintik.questiondoctor.domain.model.QuestionUnderReview
import nl.vintik.questiondoctor.domain.model.ReviewDimension
import nl.vintik.questiondoctor.domain.model.Verdict
import nl.vintik.questiondoctor.infra.aws.core.config.ReviewTuning
import org.junit.jupiter.api.Assertions.assertEquals

/**
 * Property 10 for [BedrockReviewAdapter.assess]: **self-correction is bounded by the configured
 * maximum** (see the design doc, section 4 — the self-correction loop; Req 9.2/9.3/9.7).
 *
 * The adapter's bounded self-correction loop runs a *total* of `maxRetries + 1` attempts: one initial
 * attempt plus up to `maxRetries` corrective re-invocations. When **every** attempt returns
 * schema-invalid output, the loop must:
 *  - invoke Bedrock's Converse API **exactly** `maxRetries + 1` times — never more (never an unbounded
 *    or off-by-one loop), and never fewer, and
 *  - then fail safe, returning an [EvidenceBasis.INSUFFICIENT_BASIS]
 *    [nl.vintik.questiondoctor.domain.model.Assessment] (verdict [Verdict.INSUFFICIENT_BASIS]) rather
 *    than ever serving the schema-invalid content (Req 9.3).
 *
 * The boundary case `maxRetries = 0` (Req 9.7) means **exactly one** invocation and an immediate
 * fail-safe on the first invalid response — it is included directly in the generator's range.
 *
 * As a complementary positive control (only when `maxRetries >= 1`): if the first attempt is invalid
 * but the second attempt is valid, the loop stops at the first valid response — exactly **two**
 * invocations and an `Ok` [nl.vintik.questiondoctor.domain.model.Assessment] (not the fail-safe) — so
 * the bound is a ceiling the loop does not exceed, not a count it always reaches.
 *
 * ## Strategy
 *
 * - `maxRetries` is generated over `0..several` (0 through 5) so both the boundary (`0`) and several
 *   retrying cases are exercised across the ≥ 100 required iterations.
 * - The [BedrockRuntimeClient] is a MockK mock whose suspend `converse` is stubbed to **always** return
 *   a well-formed Converse response whose message text is deliberately *not* a valid [DimensionResponse]
 *   (plain non-JSON text). The response envelope is valid so the adapter reads the text successfully;
 *   the text itself always fails the real [OutputSchemaValidator], driving the full retry budget.
 * - The invocation count is asserted with `coVerify(exactly = maxRetries + 1)` — this is the decisive
 *   assertion: it proves the loop ran the whole budget and not one call more or fewer.
 * - The adapter is built with the **real** [PromptBuilderService] and [OutputSchemaValidator] (as the
 *   kill-switch property does), `aiReviewEnabled = true`, and a generous `maxInputChars` so the input
 *   cap never short-circuits — the only thing ending the loop is the retry bound. Bedrock is never
 *   actually called (the client is mocked; see the testing-and-evals steering).
 *
 * [assess] is a `suspend` function, so each case runs inside [runBlocking].
 *
 * Validates: Requirements 9.2, 9.3, 9.7
 */
class BoundedSelfCorrectionPropertyTest {

    // --- (a) every attempt invalid: exactly maxRetries + 1 invocations, then fail safe -------------

    @Property(tries = 200)
    fun `all-invalid output is bounded to maxRetries plus one invocations then fails safe`(
        @ForAll @IntRange(min = 0, max = 5) maxRetries: Int,
        @ForAll("dimensions") dimension: ReviewDimension,
        @ForAll("questions") question: QuestionUnderReview,
    ) {
        val client = mockk<BedrockRuntimeClient>()
        // Every invocation returns the same well-formed envelope carrying schema-invalid text, so the
        // adapter exhausts the entire retry budget.
        coEvery { client.converse(any()) } returns responseWithText(SCHEMA_INVALID_TEXT)

        val adapter = adapter(client, maxRetries)

        val assessment = runBlocking { adapter.assess(dimension, question) }

        // Decisive bound: the loop invoked Bedrock exactly maxRetries + 1 times — no more, no fewer.
        coVerify(exactly = maxRetries + 1) { client.converse(any()) }

        // Never serve invalid content: the fail-safe is an INSUFFICIENT_BASIS assessment.
        assertEquals(
            EvidenceBasis.INSUFFICIENT_BASIS,
            assessment.evidenceBasis,
            "exhausting self-correction (maxRetries=$maxRetries) must fail safe to INSUFFICIENT_BASIS for $dimension",
        )
        assertEquals(
            Verdict.INSUFFICIENT_BASIS,
            assessment.verdict,
            "the fail-safe assessment must carry the INSUFFICIENT_BASIS verdict for $dimension",
        )
    }

    // --- (b) boundary maxRetries = 0: exactly one invocation ---------------------------------------

    @Property(tries = 200)
    fun `maxRetries of zero invokes exactly once then fails safe`(
        @ForAll("dimensions") dimension: ReviewDimension,
        @ForAll("questions") question: QuestionUnderReview,
    ) {
        val client = mockk<BedrockRuntimeClient>()
        coEvery { client.converse(any()) } returns responseWithText(SCHEMA_INVALID_TEXT)

        val adapter = adapter(client, maxRetries = 0)

        val assessment = runBlocking { adapter.assess(dimension, question) }

        coVerify(exactly = 1) { client.converse(any()) }
        assertEquals(
            EvidenceBasis.INSUFFICIENT_BASIS,
            assessment.evidenceBasis,
            "maxRetries=0 must invoke exactly once and fail safe to INSUFFICIENT_BASIS for $dimension",
        )
    }

    // --- (c) positive control: first invalid, second valid -> stops at two invocations, returns Ok -

    @Property(tries = 200)
    fun `a valid response on the second attempt stops the loop with an Ok assessment`(
        @ForAll @IntRange(min = 1, max = 5) maxRetries: Int,
        @ForAll("questions") question: QuestionUnderReview,
    ) {
        // A general (non-difficulty) dimension so the valid body needs no depthOfKnowledge field.
        val dimension = ReviewDimension.FACTUAL_CORRECTNESS

        val client = mockk<BedrockRuntimeClient>()
        // First call: schema-invalid; every subsequent call: a valid DimensionResponse. The loop must
        // stop as soon as the second (valid) response arrives — before the budget is exhausted.
        coEvery { client.converse(any()) } returnsMany listOf(
            responseWithText(SCHEMA_INVALID_TEXT),
            responseWithText(validBodyFor(dimension)),
        )

        val adapter = adapter(client, maxRetries)

        val assessment = runBlocking { adapter.assess(dimension, question) }

        // Stopped at the first valid response: exactly two invocations, regardless of the larger budget.
        coVerify(exactly = 2) { client.converse(any()) }

        // The returned assessment is the validated one, not the INSUFFICIENT_BASIS fail-safe.
        assertEquals(
            Verdict.PASS,
            assessment.verdict,
            "a valid second response must be returned as-is (verdict PASS), not the fail-safe",
        )
        assertEquals(
            EvidenceBasis.MODEL_KNOWLEDGE,
            assessment.evidenceBasis,
            "a valid second response's evidence basis must pass through unchanged",
        )
    }

    private fun adapter(client: BedrockRuntimeClient, maxRetries: Int): BedrockReviewAdapter =
        BedrockReviewAdapter(
            promptBuilder = PromptBuilderService(maxReferenceEntries = MAX_REFERENCE_ENTRIES),
            client = client,
            modelId = MODEL_ID,
            tuning = tuning(maxRetries),
            aiReviewEnabled = true,
            outputValidator = OutputSchemaValidator(maxOutputChars = MAX_OUTPUT_CHARS),
        )

    @Provide
    fun dimensions(): Arbitrary<ReviewDimension> =
        Arbitraries.of(*ReviewDimension.entries.toTypedArray())

    /**
     * Simple, well-formed questions that render to a prompt comfortably under [MAX_INPUT_CHARS], so the
     * input cap never short-circuits and the retry bound is the only thing ending the loop. Both
     * formats and an optional [ExamContext] are generated so the bound holds across the input space.
     */
    @Provide
    fun questions(): Arbitrary<QuestionUnderReview> {
        val formats = Arbitraries.of(*QuestionFormat.entries.toTypedArray())
        val stems = Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(120)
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

    /** Either no context, or a context carrying any mix of the optional fields. */
    private fun examContexts(): Arbitrary<ExamContext?> {
        val present: Arbitrary<ExamContext?> = Combinators.combine(
            Arbitraries.strings().alpha().ofMinLength(0).ofMaxLength(30),
            Arbitraries.of(*DifficultyLevel.entries.toTypedArray()).injectNull(0.5),
            Arbitraries.strings().alpha().ofMinLength(0).ofMaxLength(40),
            Arbitraries.strings().alpha().ofMinLength(0).ofMaxLength(20).list().ofMaxSize(4),
        ).`as` { name, difficulty, objective, refs ->
            ExamContext(
                examName = name.ifBlank { null },
                targetDifficulty = difficulty,
                objective = objective.ifBlank { null },
                referenceMaterial = refs,
            )
        }
        return Arbitraries.oneOf(present, Arbitraries.just(null))
    }

    private companion object {
        const val MODEL_ID = "anthropic.claude-test"
        const val MAX_REFERENCE_ENTRIES = 20
        const val MAX_OUTPUT_CHARS = 10_000

        // Generous input cap so the combined system+user prompt never trips the input-size guard;
        // the retry bound is then the only thing that ends the loop.
        const val MAX_INPUT_CHARS = 1_000_000

        /** Plain text that is never a valid [DimensionResponse], so every attempt fails the schema. */
        const val SCHEMA_INVALID_TEXT = "this is not a valid JSON output schema response"

        /** A real tuning identical to production except for the varied retry budget. */
        fun tuning(maxRetries: Int) = ReviewTuning(
            maxRetries = maxRetries,
            temperature = 0.2f,
            maxTokens = 1024,
            maxInputChars = MAX_INPUT_CHARS,
            maxOutputChars = MAX_OUTPUT_CHARS,
            maxReferenceEntries = MAX_REFERENCE_ENTRIES,
        )

        /**
         * A minimal, schema-valid [DimensionResponse] JSON for a general [dimension]: the correct
         * dimension name, an allowed general verdict (PASS), a recognised evidence basis
         * (MODEL_KNOWLEDGE), a non-empty explanation, and no confidence — so the real
         * [OutputSchemaValidator] accepts it on the second attempt.
         */
        fun validBodyFor(dimension: ReviewDimension): String = buildString {
            append("{")
            append("\"dimension\":\"").append(dimension.name).append("\",")
            append("\"verdict\":\"").append(Verdict.PASS.name).append("\",")
            append("\"explanation\":\"ok\",")
            append("\"evidenceBasis\":\"").append(EvidenceBasis.MODEL_KNOWLEDGE.name).append("\"")
            append("}")
        }

        /**
         * Build a well-formed Converse response envelope whose single assistant message carries [text].
         * The envelope is valid so the adapter reads the text; whether [text] is schema-valid is what
         * the test varies. Only [ConverseResponse.output] is read by the adapter (plus the nullable
         * `usage`/`metrics`, left unset).
         */
        fun responseWithText(text: String): ConverseResponse = ConverseResponse {
            stopReason = StopReason.EndTurn
            output = ConverseOutput.Message(
                Message {
                    role = ConversationRole.Assistant
                    content = listOf(ContentBlock.Text(text))
                },
            )
        }
    }
}
