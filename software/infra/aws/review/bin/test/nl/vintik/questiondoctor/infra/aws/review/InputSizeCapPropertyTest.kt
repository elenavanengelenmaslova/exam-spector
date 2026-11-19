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
import io.mockk.confirmVerified
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.questiondoctor.domain.model.EvidenceBasis
import nl.vintik.questiondoctor.domain.model.QuestionFormat
import nl.vintik.questiondoctor.domain.model.QuestionOption
import nl.vintik.questiondoctor.domain.model.QuestionUnderReview
import nl.vintik.questiondoctor.domain.model.ReviewDimension
import nl.vintik.questiondoctor.domain.model.Verdict
import nl.vintik.questiondoctor.infra.aws.core.config.ReviewTuning
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals

/**
 * Property 13 (input half) for [BedrockReviewAdapter.assess]: **the input size cap is enforced before
 * any Bedrock call** (see the design doc, section 4, step 3; Req 8.5).
 *
 * After rendering (the hard precondition for invocation), the adapter sums the system and user prompt
 * lengths and, when that total exceeds [ReviewTuning.maxInputChars], returns a fail-safe
 * [EvidenceBasis.INSUFFICIENT_BASIS] [nl.vintik.questiondoctor.domain.model.Assessment] **without
 * invoking** the Converse API. This test straddles that boundary with a *real* [PromptBuilderService]
 * so the cap, not the content, is demonstrably the only thing separating the two cases:
 *
 *  - **Over the cap** (rendered length `>` cap): [assess] must return `INSUFFICIENT_BASIS` and the
 *    faked [BedrockRuntimeClient] must receive **zero** `converse` calls.
 *  - **Under the cap** (generous cap, same question): with the fake returning a valid
 *    [DimensionResponse] JSON for the requested dimension, `converse` **is** invoked exactly once and
 *    the mapped assessment is returned — proving the cap is the reason the over-cap case short-circuits.
 *
 * ## Strategy
 *
 * The real [PromptBuilderService] renders each generated question first; the actual rendered length is
 * then measured and the cap is set *relative to that measured length* — one below it for the over-cap
 * case, comfortably above it for the under-cap case. This removes any dependence on exact template
 * sizes and guarantees the boundary is crossed in the intended direction every run.
 *
 * Bedrock is never called: the [BedrockRuntimeClient] is a MockK mock. On the over-cap path it has no
 * stubbed behaviour and `coVerify(exactly = 0) { client.converse(any()) }` + [confirmVerified] prove
 * no interaction at all. On the under-cap path `converse` is stubbed to return a locally-built
 * [ConverseResponse] — a real SDK response object, assembled in the test, never a network call (see the
 * testing-and-evals steering).
 *
 * [assess] is a `suspend` function, so each case runs inside [runBlocking].
 *
 * Validates: Requirements 8.5
 */
class InputSizeCapPropertyTest {

    // --- (a) Over the cap: INSUFFICIENT_BASIS and zero Bedrock calls -------------------------------

    @Property(tries = 200)
    fun `rendered input over the cap fails safe with INSUFFICIENT_BASIS and zero Bedrock calls`(
        @ForAll("dimensions") dimension: ReviewDimension,
        @ForAll("questions") question: QuestionUnderReview,
    ) {
        val promptBuilder = PromptBuilderService(maxReferenceEntries = MAX_REFERENCE_ENTRIES)
        val renderedLength = promptBuilder.renderedLength(dimension, question)

        // Set the cap strictly below the measured rendered length so the combined input exceeds it.
        val cap = renderedLength - 1
        val adapterTuning = tuning.copy(maxInputChars = cap)

        // Strict mock with no stubbed behaviour: any received call would be an unexpected interaction.
        val client = mockk<BedrockRuntimeClient>()

        val adapter = BedrockReviewAdapter(
            promptBuilder = promptBuilder,
            client = client,
            modelId = MODEL_ID,
            tuning = adapterTuning,
            aiReviewEnabled = true,
            outputValidator = OutputSchemaValidator(maxOutputChars = adapterTuning.maxOutputChars),
        )

        val assessment = runBlocking { adapter.assess(dimension, question) }

        assertEquals(
            EvidenceBasis.INSUFFICIENT_BASIS,
            assessment.evidenceBasis,
            "rendered length $renderedLength over cap $cap must yield INSUFFICIENT_BASIS for $dimension",
        )
        assertEquals(
            Verdict.INSUFFICIENT_BASIS,
            assessment.verdict,
            "the input-cap fail-safe assessment must carry the INSUFFICIENT_BASIS verdict for $dimension",
        )

        // The decisive assertion: Bedrock was never invoked and the client saw no interaction at all.
        coVerify(exactly = 0) { client.converse(any()) }
        confirmVerified(client)
    }

    // --- (b) Complementary: under a generous cap the same question DOES invoke Converse ------------

    @Property(tries = 200)
    fun `rendered input at or under the cap invokes Converse exactly once`(
        @ForAll("dimensions") dimension: ReviewDimension,
        @ForAll("questions") question: QuestionUnderReview,
    ) {
        val promptBuilder = PromptBuilderService(maxReferenceEntries = MAX_REFERENCE_ENTRIES)
        val renderedLength = promptBuilder.renderedLength(dimension, question)

        // A cap comfortably above the rendered length: the input cap cannot be the reason to stop.
        val cap = renderedLength + GENEROUS_HEADROOM
        val adapterTuning = tuning.copy(maxInputChars = cap)

        // Fake Converse returning a valid, schema-conformant response for the requested dimension.
        val client = mockk<BedrockRuntimeClient>()
        coEvery { client.converse(any()) } returns converseResponseFor(dimension)

        val adapter = BedrockReviewAdapter(
            promptBuilder = promptBuilder,
            client = client,
            modelId = MODEL_ID,
            tuning = adapterTuning,
            aiReviewEnabled = true,
            outputValidator = OutputSchemaValidator(maxOutputChars = adapterTuning.maxOutputChars),
        )

        val assessment = runBlocking { adapter.assess(dimension, question) }

        // Converse WAS invoked exactly once — the cap is the only thing that short-circuits case (a).
        coVerify(exactly = 1) { client.converse(any()) }
        confirmVerified(client)

        // And the valid response was mapped through rather than failing safe: a genuine assessment,
        // not the input-cap fallback.
        assertEquals(
            dimension,
            assessment.dimension,
            "the mapped assessment must be for the requested dimension $dimension",
        )
        assertNotEquals(
            EvidenceBasis.INSUFFICIENT_BASIS,
            assessment.evidenceBasis,
            "under a generous cap a valid response must be mapped, not failed safe, for $dimension",
        )
    }

    /** The rendered input length the adapter measures against the cap: `system.length + user.length`. */
    private fun PromptBuilderService.renderedLength(
        dimension: ReviewDimension,
        question: QuestionUnderReview,
    ): Int {
        val rendered = render(dimension, question)
        return rendered.system.length + rendered.user.length
    }

    /**
     * A real SDK [ConverseResponse] wrapping a single assistant text block whose body is a valid
     * [DimensionResponse] JSON for [dimension] — correct dimension name, an allowed verdict, a
     * recognised evidence basis, a non-empty explanation, and (only for difficulty) a depth of
     * knowledge. Built entirely in-process; no network call is made.
     */
    private fun converseResponseFor(dimension: ReviewDimension): ConverseResponse {
        val json = validResponseJson(dimension)
        return ConverseResponse {
            output = ConverseOutput.Message(
                Message {
                    role = ConversationRole.Assistant
                    content = listOf(ContentBlock.Text(json))
                },
            )
            stopReason = StopReason.EndTurn
        }
    }

    /** Minimal schema-valid JSON for [dimension] accepted by [OutputSchemaValidator]. */
    private fun validResponseJson(dimension: ReviewDimension): String {
        val verdict = when (dimension) {
            ReviewDimension.DIFFICULTY_APPROPRIATENESS -> Verdict.APPROPRIATE
            else -> Verdict.PASS
        }
        return buildString {
            append("{")
            append("\"dimension\":\"").append(dimension.name).append("\",")
            append("\"verdict\":\"").append(verdict.name).append("\",")
            append("\"explanation\":\"ok\",")
            append("\"evidenceBasis\":\"").append(EvidenceBasis.MODEL_KNOWLEDGE.name).append("\"")
            if (dimension == ReviewDimension.DIFFICULTY_APPROPRIATENESS) {
                append(",\"depthOfKnowledge\":\"RECALL\"")
            }
            append("}")
        }
    }

    @Provide
    fun dimensions(): Arbitrary<ReviewDimension> =
        Arbitraries.of(*ReviewDimension.entries.toTypedArray())

    /**
     * Well-formed questions that render cleanly, with a stem whose length varies widely so the measured
     * rendered length — and therefore the straddling cap — covers a broad range. No [ExamContext] is
     * needed to exercise the cap; the stem alone provides the variation, and conditional dimensions
     * still render their (context-free) templates. Structural validity is irrelevant here (the adapter
     * does not validate structure), but the questions are kept well-formed so rendering always succeeds.
     */
    @Provide
    fun questions(): Arbitrary<QuestionUnderReview> {
        val formats = Arbitraries.of(*QuestionFormat.entries.toTypedArray())
        val stems = Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(400)
        return Combinators.combine(formats, stems, optionCounts())
            .`as` { format, stem, optionCount ->
                QuestionUnderReview(
                    stem = stem,
                    options = options(optionCount),
                    format = format,
                    examContext = null,
                )
            }
    }

    @Provide
    fun optionCounts(): Arbitrary<Int> = Arbitraries.integers().between(2, 5)

    private fun options(count: Int): List<QuestionOption> =
        (0 until count).map { index ->
            QuestionOption(
                id = "opt-${index + 1}",
                text = "option ${index + 1}",
                isCorrect = index == 0,
                explanation = if (index == 0) "because it is correct" else null,
            )
        }

    private companion object {
        const val MODEL_ID = "anthropic.claude-test"
        const val MAX_REFERENCE_ENTRIES = 20

        /** Headroom added to the rendered length for the under-cap case so the cap cannot be the cause. */
        const val GENEROUS_HEADROOM = 10_000

        /** A real tuning with ordinary defaults; `maxInputChars` is overridden per case via `copy`. */
        val tuning = ReviewTuning(
            maxRetries = 0,
            temperature = 0.2f,
            maxTokens = 1024,
            maxInputChars = 50_000,
            maxOutputChars = 10_000,
            maxReferenceEntries = MAX_REFERENCE_ENTRIES,
        )
    }
}
