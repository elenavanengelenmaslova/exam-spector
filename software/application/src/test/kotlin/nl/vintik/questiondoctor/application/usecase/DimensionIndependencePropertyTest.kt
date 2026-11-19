package nl.vintik.questiondoctor.application.usecase

import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.constraints.IntRange
import nl.vintik.questiondoctor.application.port.AiReviewPort
import nl.vintik.questiondoctor.domain.model.Assessment
import nl.vintik.questiondoctor.domain.model.EvidenceBasis
import nl.vintik.questiondoctor.domain.model.ExamContext
import nl.vintik.questiondoctor.domain.model.QuestionFormat
import nl.vintik.questiondoctor.domain.model.QuestionOption
import nl.vintik.questiondoctor.domain.model.QuestionUnderReview
import nl.vintik.questiondoctor.domain.model.ReviewDimension
import nl.vintik.questiondoctor.domain.model.ReviewReport
import nl.vintik.questiondoctor.domain.model.Suggestion
import nl.vintik.questiondoctor.domain.model.Verdict
import nl.vintik.questiondoctor.domain.rule.ApplicableDimensions
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * Property 6: Dimension independence (Validates: Requirements 6.4).
 *
 * The use case assesses each applicable dimension independently: one dimension's assessment is computed
 * only from the question + context, never from another dimension's result. This test proves that by
 * holding a structurally valid question fixed while varying the mocked [AiReviewPort] output for one
 * dimension (A) between two runs, and asserting a *different* dimension (B) produces a byte-for-byte
 * identical [Assessment] across both runs.
 *
 * The mock answers purely on the requested dimension, so if the use case ever let A's result influence
 * B's, this property would fail.
 */
class DimensionIndependencePropertyTest {

    @Property(tries = 200)
    fun `varying one dimension's assessment never changes another dimension's assessment`(
        @ForAll("structurallyValidQuestions") question: QuestionUnderReview,
        @ForAll("assessmentContents") contentA1: AssessmentContent,
        @ForAll("assessmentContents") contentA2: AssessmentContent,
        @ForAll("assessmentContents") contentB: AssessmentContent,
        @ForAll @IntRange(min = 0, max = 6) dimensionPicker: Int,
    ) = runTest {
        val applicable = ApplicableDimensions.forContext(question.examContext)
        // The general set guarantees at least five dimensions, so a distinct A/B pair always exists.
        val dimensionA = applicable[dimensionPicker % applicable.size]
        val dimensionB = applicable.first { it != dimensionA }

        // The mocked port answers per requested dimension: A's content varies between runs, B is held
        // fixed, and every other applicable dimension gets a deterministic placeholder keyed on its
        // name so the two runs differ only in A's content.
        fun assessmentFor(dimension: ReviewDimension, aContent: AssessmentContent): Assessment =
            when (dimension) {
                dimensionA -> aContent.toAssessment(dimension)
                dimensionB -> contentB.toAssessment(dimension)
                else -> AssessmentContent.placeholder(dimension.name).toAssessment(dimension)
            }

        suspend fun runWith(aContent: AssessmentContent): ReviewReport {
            val port = mockk<AiReviewPort>()
            coEvery { port.assess(any(), question) } answers {
                assessmentFor(firstArg(), aContent)
            }
            val outcome = ReviewQuestionUseCase(port).execute(question)
            check(outcome is ReviewOutcome.Reviewed) { "structurally valid question must be Reviewed" }
            return outcome.report
        }

        val bRun1 = runWith(contentA1).assessment(dimensionB)
        val bRun2 = runWith(contentA2).assessment(dimensionB)

        assertNotNull(bRun1, "dimension B must be present in run 1")
        assertNotNull(bRun2, "dimension B must be present in run 2")
        // Independence: B's assessment is byte-for-byte identical even though A's content changed.
        assertEquals(bRun1, bRun2, "changing dimension A's assessment must not change dimension B's")
    }

    // --- Generators -------------------------------------------------------------------------------

    /**
     * Content that can vary independently per dimension: verdict, explanation, confidence, evidence
     * basis, suggestions. Confidence is constrained so the honesty invariant on [Assessment] always
     * holds (INSUFFICIENT_BASIS never high-confidence).
     */
    data class AssessmentContent(
        val verdict: Verdict,
        val explanation: String,
        val evidenceBasis: EvidenceBasis,
        val confidence: Double?,
        val suggestion: String?,
    ) {
        fun toAssessment(dimension: ReviewDimension): Assessment {
            // Keep confidence within the honesty invariant: INSUFFICIENT_BASIS must not be high.
            val safeConfidence = when {
                confidence == null -> null
                evidenceBasis == EvidenceBasis.INSUFFICIENT_BASIS -> confidence.coerceAtMost(0.4)
                else -> confidence
            }
            return Assessment(
                dimension = dimension,
                verdict = verdict,
                explanation = explanation.ifBlank { "explanation for ${dimension.name}" },
                suggestions = suggestion?.let { listOf(Suggestion(it)) } ?: emptyList(),
                evidenceBasis = evidenceBasis,
                confidence = safeConfidence,
                depthOfKnowledge = null,
            )
        }

        companion object {
            fun placeholder(key: String): AssessmentContent = AssessmentContent(
                verdict = Verdict.PASS,
                explanation = "baseline $key",
                evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE,
                confidence = 0.5,
                suggestion = null,
            )
        }
    }

    @Provide
    fun assessmentContents(): Arbitrary<AssessmentContent> {
        val verdicts = Arbitraries.of(*Verdict.entries.toTypedArray())
        val explanations = Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(40)
        val bases = Arbitraries.of(*EvidenceBasis.entries.toTypedArray())
        val confidences = Arbitraries.doubles().between(0.0, 1.0).injectNull(0.3)
        val suggestions = Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(20).injectNull(0.5)
        return Combinators.combine(verdicts, explanations, bases, confidences, suggestions)
            .`as`(::AssessmentContent)
    }

    /**
     * Structurally valid questions whose context varies so the applicable-dimension set ranges over
     * the five general dimensions plus the two conditional ones (objective / reference). Keeping the
     * question structurally valid keeps the use case on the Reviewed path, where independence matters.
     */
    @Provide
    fun structurallyValidQuestions(): Arbitrary<QuestionUnderReview> {
        val stems = Arbitraries.strings().alpha().ofMinLength(5).ofMaxLength(60)
        val includeObjective = Arbitraries.of(true, false)
        val includeReference = Arbitraries.of(true, false)
        return Combinators.combine(stems, includeObjective, includeReference)
            .`as` { stem, withObjective, withReference ->
                // MULTIPLE_CHOICE with exactly one correct option and two distinct options.
                val options = listOf(
                    QuestionOption(id = "a", text = "option alpha", isCorrect = true),
                    QuestionOption(id = "b", text = "option beta", isCorrect = false),
                )
                val context = if (withObjective || withReference) {
                    ExamContext(
                        objective = if (withObjective) "Explain core concepts" else null,
                        referenceMaterial = if (withReference) listOf("reference one") else emptyList(),
                    )
                } else {
                    null
                }
                QuestionUnderReview(
                    stem = stem,
                    options = options,
                    format = QuestionFormat.MULTIPLE_CHOICE,
                    examContext = context,
                )
            }
    }
}
