package nl.vintik.examspector.infra.aws.agenttools.tool

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.Tag
import nl.vintik.examspector.application.port.AiReviewPort
import nl.vintik.examspector.application.usecase.ReviewQuestionUseCase
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.Verdict
import kotlin.test.assertEquals

/**
 * Property 13: The tool owns the revalidation result.
 *
 * For any agent-supplied `revalidation` in the arguments, the returned revalidation equals the one the
 * tool computes from the proposal alone.
 *
 * **Validates: Requirements 5.1, 5.2**
 */
@Tag("Property 13")
class RevalidateToolOwnsResultPropertyTest {
    /** Deterministic port: the verdict depends only on the question, never on anything the agent claims. */
    private class DeterministicReviewPort : AiReviewPort {
        override suspend fun assess(dimension: ReviewDimension, question: QuestionUnderReview): Assessment =
            Assessment(
                dimension = dimension,
                verdict = if (question.stem.length % 2 == 0) Verdict.PASS else Verdict.FAIL,
                explanation = "stem length ${question.stem.length}",
                evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE,
                confidence = 0.8,
            )
    }

    private fun handler() = RevalidateCorrectedQuestionHandler(ReviewQuestionUseCase(DeterministicReviewPort()))

    private val ids = listOf("A", "B", "C", "D", "E")

    private fun option(id: String, correct: Boolean): Map<String, Any?> =
        mapOf("id" to id, "text" to "text $id", "isCorrect" to correct, "explanation" to "why $id")

    /** Valid and structurally invalid proposals (no correct option / several in MULTIPLE_CHOICE). */
    @Provide
    fun proposals(): Arbitrary<Map<String, Any?>> =
        Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(30).flatMap { stem ->
            Arbitraries.integers().between(2, 5).flatMap { n ->
                Arbitraries.integers().between(0, 2).map { correctCount ->
                    mapOf(
                        "question" to mapOf(
                            "stem" to stem,
                            "format" to "MULTIPLE_CHOICE",
                            "options" to (0 until n).map { option(ids[it], it < correctCount) },
                        ),
                    )
                }
            }
        }

    /** Agent claims: well-formed passes, garbage, wrong types, and null. */
    @Provide
    fun claimedRevalidations(): Arbitrary<Any?> {
        val passing = mapOf(
            "structural" to mapOf("type" to "Valid"),
            "review" to null,
            "complete" to true,
        )
        return Arbitraries.oneOf(
            Arbitraries.just<Any?>(passing),
            Arbitraries.just<Any?>(emptyMap<String, Any?>()),
            Arbitraries.just<Any?>(null),
            Arbitraries.strings().ofMaxLength(20).map<Any?> { it },
            Arbitraries.of(true, false).map<Any?> { mapOf("complete" to it, "structural" to "VALID") },
        )
    }

    @Property(tries = 200)
    fun `returned revalidation equals the one computed from the proposal alone`(
        @ForAll("proposals") proposal: Map<String, Any?>,
        @ForAll("claimedRevalidations") claimed: Any?,
    ) {
        val computed = handler().handle(proposal)
        val withClaim = handler().handle(proposal + ("revalidation" to claimed))

        assertEquals("SUCCEEDED", computed["status"])
        assertEquals(computed, withClaim)
    }
}
