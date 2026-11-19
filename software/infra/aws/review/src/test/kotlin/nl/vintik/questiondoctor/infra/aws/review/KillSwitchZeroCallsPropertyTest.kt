package nl.vintik.questiondoctor.infra.aws.review

import aws.sdk.kotlin.services.bedrockruntime.BedrockRuntimeClient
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
 * Property 4 for [BedrockReviewAdapter.assess]: **zero Bedrock calls when the kill switch is disabled.**
 *
 * When [BedrockReviewAdapter] is constructed with `aiReviewEnabled = false`, every call to `assess` —
 * for any dimension and any question — must short-circuit on the master kill switch (Req 9.5):
 *  - return a fail-safe [EvidenceBasis.INSUFFICIENT_BASIS] [nl.vintik.questiondoctor.domain.model.Assessment]
 *    (carrying the [Verdict.INSUFFICIENT_BASIS] verdict), and
 *  - make **zero** calls to the [BedrockRuntimeClient] — no `converse`, no interaction at all.
 *
 * ## Strategy
 *
 * The [BedrockRuntimeClient] is a MockK mock with **no stubbed behaviour**: `coVerify(exactly = 0)`
 * over its `converse` suspend fun plus [confirmVerified] assert the Converse API was never invoked and
 * that the client saw no interaction whatsoever, so Bedrock is never called (see testing-and-evals
 * steering). The other collaborators are the **real** components the task calls for — a genuine
 * [PromptBuilderService] and [OutputSchemaValidator] and a real [ReviewTuning]. They are never reached
 * on the kill-switch path (the switch is checked before rendering), but constructing the adapter
 * exactly as production does keeps the property honest about what it exercises.
 *
 * `assess` is a `suspend` function, so each case runs inside [runBlocking]. Generated questions span
 * both formats and the full dimension set, with and without an [ExamContext], so the zero-call
 * guarantee is asserted across the whole input space rather than one shape.
 *
 * Validates: Requirements 9.5
 */
class KillSwitchZeroCallsPropertyTest {

    @Property(tries = 200)
    fun `kill switch disabled yields INSUFFICIENT_BASIS and zero Bedrock calls`(
        @ForAll("dimensions") dimension: ReviewDimension,
        @ForAll("questions") question: QuestionUnderReview,
    ) {
        // Strict mock with no stubbed behaviour: any received call would be an unexpected interaction.
        val client = mockk<BedrockRuntimeClient>()

        val adapter = BedrockReviewAdapter(
            promptBuilder = PromptBuilderService(maxReferenceEntries = MAX_REFERENCE_ENTRIES),
            client = client,
            modelId = MODEL_ID,
            tuning = tuning,
            aiReviewEnabled = false,
            outputValidator = OutputSchemaValidator(maxOutputChars = tuning.maxOutputChars),
        )

        val assessment = runBlocking { adapter.assess(dimension, question) }

        assertEquals(
            EvidenceBasis.INSUFFICIENT_BASIS,
            assessment.evidenceBasis,
            "kill switch disabled must yield an INSUFFICIENT_BASIS assessment for $dimension",
        )
        assertEquals(
            Verdict.INSUFFICIENT_BASIS,
            assessment.verdict,
            "the fail-safe assessment must carry the INSUFFICIENT_BASIS verdict for $dimension",
        )

        // The decisive assertion: the Bedrock client was never invoked and saw no interaction at all.
        coVerify(exactly = 0) { client.converse(any()) }
        confirmVerified(client)
    }

    @Provide
    fun dimensions(): Arbitrary<ReviewDimension> =
        Arbitraries.of(*ReviewDimension.entries.toTypedArray())

    /**
     * Generated questions span both formats and optionally carry an [ExamContext], so the zero-call
     * guarantee is exercised across the full input space. Structural validity is irrelevant here — the
     * adapter does not validate structure (the use case does) and never renders on the kill-switch
     * path — so the generators keep questions simple and well-formed.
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

    private companion object {
        const val MODEL_ID = "anthropic.claude-test"
        const val MAX_REFERENCE_ENTRIES = 20

        /** A real tuning with ordinary defaults; unused on the kill-switch path but wired like production. */
        val tuning = ReviewTuning(
            maxRetries = 1,
            temperature = 0.2f,
            maxTokens = 1024,
            maxInputChars = 50_000,
            maxOutputChars = 10_000,
            maxReferenceEntries = MAX_REFERENCE_ENTRIES,
        )
    }
}
