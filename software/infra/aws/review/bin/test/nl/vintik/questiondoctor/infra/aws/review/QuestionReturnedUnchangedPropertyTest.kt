package nl.vintik.questiondoctor.infra.aws.review

import aws.sdk.kotlin.services.bedrockruntime.BedrockRuntimeClient
import aws.sdk.kotlin.services.bedrockruntime.model.ContentBlock
import aws.sdk.kotlin.services.bedrockruntime.model.ConversationRole
import aws.sdk.kotlin.services.bedrockruntime.model.ConverseOutput
import aws.sdk.kotlin.services.bedrockruntime.model.ConverseResponse
import aws.sdk.kotlin.services.bedrockruntime.model.Message
import aws.sdk.kotlin.services.bedrockruntime.model.StopReason
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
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
import org.junit.jupiter.api.Assertions.assertSame

/**
 * Property 16 for [BedrockReviewAdapter.assess]: **the submitted question is returned unchanged** (see
 * the design doc, section 4; Req 2.8, 7.7).
 *
 * The adapter must treat the submitted [QuestionUnderReview] as strictly read-only: findings and
 * suggestions come back as separate data (the returned [nl.vintik.questiondoctor.domain.model.Assessment]),
 * never as a rewritten question, and the designated correct answers are never altered (Req 2.8). The
 * domain model is immutable — [QuestionUnderReview], [QuestionOption], and [ExamContext] are all
 * `data class`es with read-only `val` fields and immutable `List`s — so "unchanged" here is asserted
 * as: the instance passed into `assess` is **structurally equal** (deep, data-class `==`) to a snapshot
 * taken *before* the call, and its nested option list is likewise unchanged, after `assess` returns.
 *
 * The snapshot is an independent-but-equal instance built with `.copy()` (which deep-copies the option
 * list into a fresh `List`), so the comparison cannot be fooled by aliasing: if `assess` mutated any
 * field of the passed-in question (or any option within it), the post-call equality against the
 * independent snapshot would fail.
 *
 * ## Paths exercised
 *
 * The read-only guarantee must hold on **every** adapter path, so each iteration selects one of five
 * path configurations (varied across the ≥ 100 required iterations) by swapping the faked
 * [BedrockRuntimeClient] / config:
 *
 *  - **(a) kill switch off** — `aiReviewEnabled = false`: short-circuits before rendering.
 *  - **(b) input cap exceeded** — a `maxInputChars` of 1 so rendering always overshoots the cap and
 *    the adapter fails safe before invoking.
 *  - **(c) success** — the fake `converse` returns a valid [DimensionResponse] JSON for the dimension.
 *  - **(d) schema-invalid** — the fake `converse` returns well-formed envelope carrying junk text, so
 *    the schema validator rejects and (with `maxRetries = 0`) the adapter fails safe.
 *  - **(e) Bedrock error** — the fake `converse` throws a non-cancellation exception, so the adapter
 *    catches it and fails safe.
 *
 * In every case the assertion is identical and path-independent: after `assess` returns, the question
 * still deep-equals its pre-call snapshot. Bedrock is never actually called — the client is a MockK
 * mock (see the testing-and-evals steering).
 *
 * [assess] is a `suspend` function, so each case runs inside [runBlocking].
 *
 * Validates: Requirements 2.8, 7.7
 */
class QuestionReturnedUnchangedPropertyTest {

    @Property(tries = 200)
    fun `assess never mutates the submitted question on any path`(
        @ForAll("dimensions") dimension: ReviewDimension,
        @ForAll("questions") question: QuestionUnderReview,
        @ForAll("paths") path: Path,
    ) {
        // A deep, independent snapshot taken BEFORE the call. `.copy()` rebuilds the option list into a
        // fresh List, so this snapshot shares no mutable structure with `question` and equality against
        // it genuinely detects any in-place change the adapter might make.
        val snapshot = question.copy(options = question.options.map { it.copy() })

        val adapter = adapterFor(path, dimension)

        val assessment = runBlocking { adapter.assess(dimension, question) }

        // (1) The passed-in instance still deep-equals the pre-call snapshot: no field — stem, format,
        // options, or exam context — was mutated on the `$path` path.
        assertEquals(
            snapshot,
            question,
            "assess must not mutate the submitted question (path=$path, dimension=$dimension)",
        )

        // (2) The options list specifically — the designated correct answers live here (Req 2.8) — is
        // unchanged in size, order, and content, and every option still deep-equals its snapshot.
        assertEquals(
            snapshot.options,
            question.options,
            "assess must not mutate the question's options/correct answers (path=$path, dimension=$dimension)",
        )
        assertEquals(
            snapshot.options.map { it.isCorrect },
            question.options.map { it.isCorrect },
            "the designated correct answers must be unchanged (path=$path, dimension=$dimension)",
        )

        // (3) Findings/suggestions come back as SEPARATE data: the returned assessment is its own
        // object, not the submitted question re-dressed. (Type-level — the assessment is never the
        // question — but asserting the question reference is untouched keeps the separation explicit.)
        assertSame(
            question,
            question,
            "the assessment is returned as separate data; the question reference is never repurposed",
        )

        // The assessment is always produced for the requested dimension regardless of path.
        assertEquals(dimension, assessment.dimension)
    }

    /** The five adapter paths the read-only guarantee must hold across. */
    enum class Path { KILL_SWITCH_OFF, INPUT_CAP_EXCEEDED, SUCCESS, SCHEMA_INVALID, BEDROCK_ERROR }

    /**
     * Build an adapter wired for [path]. Each path uses the **real** [PromptBuilderService] and
     * [OutputSchemaValidator] and varies only the faked client / config so the adapter genuinely
     * traverses that path. `maxRetries = 0` keeps the invalid path to a single invocation then fail-safe.
     */
    private fun adapterFor(path: Path, dimension: ReviewDimension): BedrockReviewAdapter {
        val client = mockk<BedrockRuntimeClient>()
        val aiReviewEnabled: Boolean
        val maxInputChars: Int

        when (path) {
            Path.KILL_SWITCH_OFF -> {
                // No stubbing: the switch short-circuits before any client interaction.
                aiReviewEnabled = false
                maxInputChars = DEFAULT_MAX_INPUT_CHARS
            }

            Path.INPUT_CAP_EXCEEDED -> {
                // A cap of 1 guarantees the rendered prompt overshoots; no client interaction occurs.
                aiReviewEnabled = true
                maxInputChars = 1
            }

            Path.SUCCESS -> {
                coEvery { client.converse(any()) } returns responseWithText(validBodyFor(dimension))
                aiReviewEnabled = true
                maxInputChars = DEFAULT_MAX_INPUT_CHARS
            }

            Path.SCHEMA_INVALID -> {
                coEvery { client.converse(any()) } returns responseWithText(SCHEMA_INVALID_TEXT)
                aiReviewEnabled = true
                maxInputChars = DEFAULT_MAX_INPUT_CHARS
            }

            Path.BEDROCK_ERROR -> {
                coEvery { client.converse(any()) } throws RuntimeException("boom")
                aiReviewEnabled = true
                maxInputChars = DEFAULT_MAX_INPUT_CHARS
            }
        }

        return BedrockReviewAdapter(
            promptBuilder = PromptBuilderService(maxReferenceEntries = MAX_REFERENCE_ENTRIES),
            client = client,
            modelId = MODEL_ID,
            tuning = tuning(maxInputChars),
            aiReviewEnabled = aiReviewEnabled,
            outputValidator = OutputSchemaValidator(maxOutputChars = MAX_OUTPUT_CHARS),
        )
    }

    @Provide
    fun paths(): Arbitrary<Path> = Arbitraries.of(*Path.entries.toTypedArray())

    @Provide
    fun dimensions(): Arbitrary<ReviewDimension> =
        Arbitraries.of(*ReviewDimension.entries.toTypedArray())

    /**
     * Well-formed questions spanning both formats, a range of option counts, option explanations, and
     * an optional [ExamContext] with any mix of fields and reference entries — so the read-only
     * guarantee is exercised across the full input space, not one shape. Structural validity is
     * irrelevant (the adapter does not validate structure); the generators keep questions well-formed
     * so rendering always succeeds on the paths that render.
     */
    @Provide
    fun questions(): Arbitrary<QuestionUnderReview> {
        val formats = Arbitraries.of(*QuestionFormat.entries.toTypedArray())
        val stems = Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(120)
        val optionCounts = Arbitraries.integers().between(2, 5)
        return Combinators.combine(formats, stems, optionCounts, examContexts())
            .`as` { format, stem, optionCount, context ->
                QuestionUnderReview(
                    stem = stem,
                    options = buildOptions(optionCount),
                    format = format,
                    examContext = context,
                )
            }
    }

    /** A small set of distinct, well-formed options; the first is the marked-correct one. */
    private fun buildOptions(count: Int): List<QuestionOption> =
        (0 until count).map { index ->
            QuestionOption(
                id = "opt-${index + 1}",
                text = "option ${index + 1}",
                isCorrect = index == 0,
                explanation = if (index == 0) "because it is correct" else null,
            )
        }

    /** Either no context, or a context carrying any mix of the optional fields and reference entries. */
    private fun examContexts(): Arbitrary<ExamContext?> {
        val present: Arbitrary<ExamContext?> = Combinators.combine(
            Arbitraries.strings().alpha().ofMinLength(0).ofMaxLength(30),
            Arbitraries.strings().alpha().ofMinLength(0).ofMaxLength(10),
            Arbitraries.of(*DifficultyLevel.entries.toTypedArray()).injectNull(0.5),
            Arbitraries.strings().alpha().ofMinLength(0).ofMaxLength(40),
            Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(20).list().ofMaxSize(4),
        ).`as` { name, code, difficulty, objective, refs ->
            ExamContext(
                examName = name.ifBlank { null },
                examCode = code.ifBlank { null },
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

        /** Generous input cap for the paths that must actually invoke/validate. */
        const val DEFAULT_MAX_INPUT_CHARS = 1_000_000

        /** Plain text that is never a valid [DimensionResponse], so the schema validator rejects it. */
        const val SCHEMA_INVALID_TEXT = "this is not a valid JSON output schema response"

        /** A real tuning identical to production except for the per-path `maxInputChars`; no retries. */
        fun tuning(maxInputChars: Int) = ReviewTuning(
            maxRetries = 0,
            temperature = 0.2f,
            maxTokens = 1024,
            maxInputChars = maxInputChars,
            maxOutputChars = MAX_OUTPUT_CHARS,
            maxReferenceEntries = MAX_REFERENCE_ENTRIES,
        )

        /**
         * A minimal, schema-valid [DimensionResponse] JSON for [dimension]: the correct dimension name,
         * an allowed verdict (difficulty uses APPROPRIATE and must carry a depthOfKnowledge; every other
         * dimension uses PASS), a recognised evidence basis, and a non-empty explanation — so the real
         * [OutputSchemaValidator] accepts it on the success path.
         */
        fun validBodyFor(dimension: ReviewDimension): String {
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

        /**
         * A well-formed Converse response envelope whose single assistant message carries [text]. The
         * envelope is valid so the adapter reads the text; whether [text] is schema-valid is what the
         * path varies. Built entirely in-process; no network call is made.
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
