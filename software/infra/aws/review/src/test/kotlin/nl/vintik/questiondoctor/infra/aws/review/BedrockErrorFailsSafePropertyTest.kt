package nl.vintik.questiondoctor.infra.aws.review

import aws.sdk.kotlin.services.bedrockruntime.BedrockRuntimeClient
import aws.sdk.kotlin.services.bedrockruntime.model.AccessDeniedException
import aws.sdk.kotlin.services.bedrockruntime.model.ModelTimeoutException
import aws.sdk.kotlin.services.bedrockruntime.model.ServiceUnavailableException
import aws.sdk.kotlin.services.bedrockruntime.model.ThrottlingException
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.runBlocking
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.questiondoctor.domain.model.Assessment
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
import org.junit.jupiter.api.Assertions.assertFalse

/**
 * Property 11 for [BedrockReviewAdapter.assess]: **Bedrock errors fail safe without aborting the
 * report** (see the design doc, section 4 — the fail-safe pipeline; Req 9.4/6.5).
 *
 * The Converse call can fail for many reasons — request throttling, access denied, a model/transport
 * timeout, a transient transport error, or any other runtime failure. Whatever the cause, the adapter
 * must **contain** it per dimension: `assess` catches the error, returns a fail-safe
 * [EvidenceBasis.INSUFFICIENT_BASIS] [Assessment] (verdict [Verdict.INSUFFICIENT_BASIS]) and **never**
 * propagates the exception to the caller — so one dimension's Bedrock failure never aborts the whole
 * [nl.vintik.questiondoctor.domain.model.ReviewReport] (Req 6.5).
 *
 * The error must also **leak nothing**: no raw exception message or class detail may reach a
 * caller-facing field. The adapter returns a fixed, generic safe explanation
 * (`"The review could not be completed."`) and no suggestions. This property proves that by giving
 * every thrown exception a *distinctive* marker message and asserting that marker appears nowhere in
 * the returned assessment's [Assessment.explanation] or [Assessment.suggestions].
 *
 * ## Strategy
 *
 * - The exception **type** is varied across iterations: the real bedrockruntime service exceptions
 *   [ThrottlingException], [AccessDeniedException], [ModelTimeoutException] and
 *   [ServiceUnavailableException] (built via their SDK DSL builders with a distinctive `message`), an
 *   [IOException] standing in for a transport/timeout failure, and a generic [RuntimeException]. Each
 *   is produced by a labelled factory so a counterexample names which error type leaked or escaped.
 * - The [BedrockRuntimeClient] is a MockK mock whose suspend `converse` is stubbed to **throw** the
 *   generated exception on every call, so the fail-safe path is driven on every attempt of the
 *   self-correction loop.
 * - The adapter is built with the **real** [PromptBuilderService] and [OutputSchemaValidator], a
 *   generous `maxInputChars` so the input cap never short-circuits, and `aiReviewEnabled = true` so an
 *   invocation is genuinely attempted (the kill switch does not pre-empt it). Bedrock is never actually
 *   called (the client is mocked; see the testing-and-evals steering).
 * - [CancellationException] is intentionally **not** generated: the adapter rethrows it by design to
 *   preserve structured concurrency, so only non-cancellation errors are in scope here.
 *
 * `assess` is a `suspend` function; each case runs inside [runBlocking] — if `assess` ever let an
 * exception escape, [runBlocking] would rethrow it and the property would fail (the "does not throw"
 * assertion is implicit in reaching the subsequent assertions).
 *
 * Validates: Requirements 9.4, 6.5
 */
class BedrockErrorFailsSafePropertyTest {

    @Property(tries = 300)
    fun `any Bedrock error is caught and converted to a fail-safe INSUFFICIENT_BASIS with no leaked detail`(
        @ForAll("dimensions") dimension: ReviewDimension,
        @ForAll("questions") question: QuestionUnderReview,
        @ForAll("thrownErrors") thrown: ThrownError,
    ) {
        val client = mockk<BedrockRuntimeClient>()
        // Every Converse invocation throws the generated exception, driving the fail-safe path.
        coEvery { client.converse(any()) } throws thrown.exception

        val adapter = adapter(client)

        // Must return normally — never propagate the Bedrock error to the caller (Req 6.5). If assess
        // rethrew, runBlocking would surface it here and fail the property.
        val assessment: Assessment = runBlocking { adapter.assess(dimension, question) }

        // Fail-safe outcome: INSUFFICIENT_BASIS on both the evidence basis and the verdict (Req 9.4).
        assertEquals(
            EvidenceBasis.INSUFFICIENT_BASIS,
            assessment.evidenceBasis,
            "a ${thrown.label} from converse must fail safe to INSUFFICIENT_BASIS for $dimension",
        )
        assertEquals(
            Verdict.INSUFFICIENT_BASIS,
            assessment.verdict,
            "the fail-safe assessment must carry the INSUFFICIENT_BASIS verdict for $dimension",
        )

        // No raw error detail leaks: the distinctive thrown-message marker must appear in no
        // caller-facing field, and the generic safe explanation must be used instead.
        assertFalse(
            assessment.explanation.contains(MARKER),
            "the raw error text (${thrown.label}) must not leak into the explanation: ${assessment.explanation}",
        )
        assessment.suggestions.forEach { suggestion ->
            assertFalse(
                suggestion.message.contains(MARKER),
                "the raw error text (${thrown.label}) must not leak into a suggestion: ${suggestion.message}",
            )
        }
        assertEquals(
            SAFE_EXPLANATION,
            assessment.explanation,
            "the generic safe explanation must be used, not the thrown message text (${thrown.label})",
        )
    }

    private fun adapter(client: BedrockRuntimeClient): BedrockReviewAdapter =
        BedrockReviewAdapter(
            promptBuilder = PromptBuilderService(maxReferenceEntries = MAX_REFERENCE_ENTRIES),
            client = client,
            modelId = MODEL_ID,
            tuning = tuning,
            aiReviewEnabled = true,
            outputValidator = OutputSchemaValidator(maxOutputChars = MAX_OUTPUT_CHARS),
        )

    @Provide
    fun dimensions(): Arbitrary<ReviewDimension> =
        Arbitraries.of(*ReviewDimension.entries.toTypedArray())

    /**
     * The exception type thrown by the faked Converse call, varied across iterations. Each is tagged
     * with a human label for diagnosable counterexamples, and each carries the distinctive [MARKER] in
     * its message so the no-leak assertion is meaningful. [CancellationException] is deliberately
     * excluded — the adapter rethrows it by design.
     */
    @Provide
    fun thrownErrors(): Arbitrary<ThrownError> =
        Arbitraries.of(
            ThrownError("ThrottlingException") { ThrottlingException { message = MARKER } },
            ThrownError("AccessDeniedException") { AccessDeniedException { message = MARKER } },
            ThrownError("ModelTimeoutException") { ModelTimeoutException { message = MARKER } },
            ThrownError("ServiceUnavailableException") { ServiceUnavailableException { message = MARKER } },
            ThrownError("IOException (transport/timeout)") { IOException(MARKER) },
            ThrownError("generic RuntimeException") { RuntimeException(MARKER) },
        )

    /**
     * Simple, well-formed questions that render comfortably under [MAX_INPUT_CHARS], so the input cap
     * never short-circuits and an invocation is genuinely attempted (and then throws). Both formats and
     * an optional [ExamContext] are generated so the fail-safe holds across the input space.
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

    /** A labelled factory for one thrown exception; the label makes counterexamples diagnosable. */
    class ThrownError(val label: String, private val factory: () -> Throwable) {
        val exception: Throwable get() = factory()
        override fun toString(): String = label
    }

    private companion object {
        const val MODEL_ID = "anthropic.claude-test"
        const val MAX_REFERENCE_ENTRIES = 20
        const val MAX_OUTPUT_CHARS = 10_000

        // Generous input cap so the combined system+user prompt never trips the input-size guard; an
        // invocation is therefore genuinely attempted on every case — and then throws.
        const val MAX_INPUT_CHARS = 1_000_000

        /**
         * A distinctive marker embedded in every thrown exception's message. It is deliberately unlike
         * any safe explanation text, so finding it in a caller-facing field proves a raw-error leak.
         */
        const val MARKER = "RAW_ERROR_DETAIL_9f3c_do_not_leak"

        /** The fixed, generic, content-free explanation the adapter uses on the fail-safe paths. */
        const val SAFE_EXPLANATION = "The review could not be completed."

        /** A real tuning with ordinary defaults, except for the generous input cap above. */
        val tuning = ReviewTuning(
            maxRetries = 1,
            temperature = 0.2f,
            maxTokens = 1024,
            maxInputChars = MAX_INPUT_CHARS,
            maxOutputChars = MAX_OUTPUT_CHARS,
            maxReferenceEntries = MAX_REFERENCE_ENTRIES,
        )
    }
}
