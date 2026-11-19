package nl.vintik.questiondoctor.application.usecase

import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.questiondoctor.application.port.AiReviewPort
import nl.vintik.questiondoctor.domain.model.Assessment
import nl.vintik.questiondoctor.domain.model.EvidenceBasis
import nl.vintik.questiondoctor.domain.model.ExamContext
import nl.vintik.questiondoctor.domain.model.QuestionFormat
import nl.vintik.questiondoctor.domain.model.QuestionOption
import nl.vintik.questiondoctor.domain.model.QuestionUnderReview
import nl.vintik.questiondoctor.domain.model.ReviewDimension
import nl.vintik.questiondoctor.domain.model.Verdict
import nl.vintik.questiondoctor.domain.rule.ApplicableDimensions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf

/**
 * Property 5 for [ReviewQuestionUseCase.execute]: **exactly one assessment per applicable dimension
 * and none otherwise.**
 *
 * For any *structurally valid* [QuestionUnderReview] — with the exam context varied across all four
 * objective × reference-material combinations — the assembled [ReviewReport] carries exactly one
 * [Assessment] for each dimension admitted by [ApplicableDimensions.forContext] and no assessment for
 * any dimension outside that set. Concretely: the five general dimensions are always present,
 * [ReviewDimension.LEARNING_OBJECTIVE_ALIGNMENT] appears iff an objective is supplied, and
 * [ReviewDimension.REFERENCE_MATERIAL_SUPPORT] appears iff reference material is supplied (Req 6.1,
 * 6.2, 6.3, 6.5).
 *
 * ## Strategy
 *
 * A generator produces only structurally valid questions (so the use case never short-circuits to
 * [ReviewOutcome.StructurallyRejected]) with every combination of objective-present/absent and
 * reference-material-present/absent, so the expected dimension set varies across runs. The
 * [AiReviewPort] is a MockK mock whose `assess(dimension, question)` echoes a valid [Assessment] for
 * exactly the requested dimension, letting the test attribute every assessment in the report to a
 * single dimension request. Bedrock is never called (see testing-and-evals steering).
 *
 * Validates: Requirements 6.1, 6.2, 6.3, 6.5
 */
class OneAssessmentPerDimensionPropertyTest {

    @Property(tries = 200)
    fun `report has exactly one assessment per applicable dimension and none otherwise`(
        @ForAll("validQuestions") question: QuestionUnderReview,
    ) {
        // Mock port: echo a valid assessment for whichever dimension the use case requests.
        val port = mockk<AiReviewPort>()
        coEvery { port.assess(any(), any()) } answers {
            echoAssessment(firstArg())
        }

        val outcome = runBlocking { ReviewQuestionUseCase(port).execute(question) }

        val reviewed = assertInstanceOf(
            ReviewOutcome.Reviewed::class.java,
            outcome,
            "a structurally valid question must be Reviewed, not rejected",
        )

        val expected = ApplicableDimensions.forContext(question.examContext)
        val produced = reviewed.report.assessments.map { it.dimension }

        // Exactly one assessment per applicable dimension (multiset equality catches both a missing
        // dimension and a duplicated one), and none for any dimension outside the applicable set.
        assertEquals(
            expected.sortedBy { it.name },
            produced.sortedBy { it.name },
            "report dimensions must be exactly the applicable set, each once; " +
                "expected $expected but got $produced",
        )
    }

    /** A valid assessment that echoes the requested [dimension] back to the caller. */
    private fun echoAssessment(dimension: ReviewDimension): Assessment =
        Assessment(
            dimension = dimension,
            verdict = Verdict.PASS,
            explanation = "mocked assessment for $dimension",
            evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE,
        )

    /**
     * Structurally valid MULTIPLE_CHOICE questions (non-blank stem, two options with distinct
     * non-blank ids/texts, exactly one correct) paired with an [ExamContext] that varies across all
     * four objective × reference-material combinations. Validity guarantees the use case fans out over
     * the dimensions rather than short-circuiting.
     */
    @Provide
    fun validQuestions(): Arbitrary<QuestionUnderReview> {
        val objectivePresent: Arbitrary<Boolean> = Arbitraries.of(true, false)
        val referencePresent: Arbitrary<Boolean> = Arbitraries.of(true, false)
        val stems: Arbitrary<String> = Arbitraries.strings().alpha().ofMinLength(3).ofMaxLength(40)

        return Combinators.combine(objectivePresent, referencePresent, stems)
            .`as` { hasObjective, hasReference, stem ->
                QuestionUnderReview(
                    stem = stem,
                    format = QuestionFormat.MULTIPLE_CHOICE,
                    options = listOf(
                        QuestionOption(id = "opt-0", text = "Correct answer", isCorrect = true),
                        QuestionOption(id = "opt-1", text = "Distractor", isCorrect = false),
                    ),
                    examContext = examContext(hasObjective, hasReference),
                )
            }
    }

    /** An [ExamContext] carrying an objective and/or reference material per the flags. */
    private fun examContext(hasObjective: Boolean, hasReference: Boolean): ExamContext =
        ExamContext(
            objective = if (hasObjective) "Design resilient architectures" else null,
            referenceMaterial = if (hasReference) listOf("AWS Well-Architected Framework") else emptyList(),
        )
}
