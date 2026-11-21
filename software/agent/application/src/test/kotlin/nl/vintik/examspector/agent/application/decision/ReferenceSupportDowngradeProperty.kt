package nl.vintik.examspector.agent.application.decision

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.Tag
import nl.vintik.examspector.agent.domain.model.ProposalId
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ReferenceSupportDowngradeProperty {
    private val original = QuestionUnderReview(
        stem = "Original?",
        options = listOf(QuestionOption("a", "A", true, "why a"), QuestionOption("b", "B", false, "why b")),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )

    @Provide
    fun reports(): Arbitrary<ReviewReport> {
        val assessment = Arbitraries.of(*ReviewDimension.values()).flatMap { dimension ->
            Arbitraries.of(*Verdict.values()).flatMap { verdict ->
                Arbitraries.of(*EvidenceBasis.values()).map { basis ->
                    Assessment(dimension, verdict, "x", evidenceBasis = basis)
                }
            }
        }
        return assessment.list().ofMaxSize(10).map { ReviewReport(it) }
    }

    /**
     * Property 17: Reference-support basis is downgraded when nothing was retrieved.
     * **Validates: Requirements 6.5**
     */
    @Tag("Property 17")
    @Property(tries = 200)
    fun `with nothing retrieved no reference support assessment keeps supplied guidelines and others are unchanged`(
        @ForAll("reports") report: ReviewReport,
    ) {
        val assembled = ReportAssembler.assemble(
            ReportAssembler.Input(
                original = original,
                run = ObservedRun(
                    listOf(
                        ObservedCall(
                            ToolResult.Succeeded(ToolName.REVIEW_QUESTION, ToolPayload.Opaque),
                            ObservedToolBody.Review(QuestionDigest.of(original), ReviewOutcome.Reviewed(report)),
                        ),
                    ),
                ),
                maxAttempts = 3,
                proposalId = ProposalId("p-1"),
            ),
        )

        val result = assertNotNull(assembled.review)
        assertEquals(report.assessments.size, result.assessments.size)
        report.assessments.zip(result.assessments).forEach { (before, after) ->
            if (before.dimension == ReviewDimension.REFERENCE_MATERIAL_SUPPORT) {
                assertTrue(after.evidenceBasis != EvidenceBasis.SUPPLIED_GUIDELINES)
                val expected = if (before.evidenceBasis == EvidenceBasis.SUPPLIED_GUIDELINES) {
                    EvidenceBasis.MODEL_KNOWLEDGE
                } else {
                    before.evidenceBasis
                }
                assertEquals(before.copy(evidenceBasis = expected), after)
            } else {
                assertEquals(before, after)
            }
        }
    }
}
