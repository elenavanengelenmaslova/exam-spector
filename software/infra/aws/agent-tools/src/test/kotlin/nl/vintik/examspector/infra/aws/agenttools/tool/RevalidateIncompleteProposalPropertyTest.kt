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
 * Property 8: Incomplete proposals are rejected without a model call.
 *
 * **Validates: Requirements 3.1, 3.2**
 */
@Tag("Property 8")
class RevalidateIncompleteProposalPropertyTest {
    private class RecordingReviewPort : AiReviewPort {
        var calls = 0
            private set

        override suspend fun assess(dimension: ReviewDimension, question: QuestionUnderReview): Assessment {
            calls++
            return Assessment(
                dimension = dimension,
                verdict = Verdict.PASS,
                explanation = "x",
                evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE,
                confidence = 0.9,
            )
        }
    }

    private fun option(id: String, correct: Boolean, explanation: String?): Map<String, Any?> =
        buildMap {
            put("id", id)
            put("text", "text $id")
            put("isCorrect", correct)
            if (explanation != null) put("explanation", explanation)
        }

    private fun question(stem: String?, options: List<Map<String, Any?>>): Map<String, Any?> =
        mapOf(
            "question" to buildMap {
                if (stem != null) put("stem", stem)
                put("format", "MULTIPLE_CHOICE")
                put("options", options)
            },
        )

    private val ids = listOf("A", "B", "C", "D", "E")

    /** Absent (null), empty or whitespace-only text. */
    private fun missingText(): Arbitrary<String?> =
        Arbitraries.of<String?>(null, "", " ", "  ", "\t", "\n", " \t\n ")

    private fun validStem(): Arbitrary<String> =
        Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(40)

    @Provide
    fun incompleteArguments(): Arbitrary<Map<String, Any?>> {
        val noStem: Arbitrary<Map<String, Any?>> =
            Arbitraries.integers().between(2, 5).flatMap { n ->
                missingText().map { stem ->
                    question(stem, (0 until n).map { option(ids[it], it == 0, "why ${ids[it]}") })
                }
            }
        val fewOptions: Arbitrary<Map<String, Any?>> =
            validStem().flatMap { stem ->
                Arbitraries.integers().between(0, 1).map { n ->
                    question(stem, (0 until n).map { option(ids[it], true, "why ${ids[it]}") })
                }
            }
        val missingExplanation: Arbitrary<Map<String, Any?>> =
            validStem().flatMap { stem ->
                Arbitraries.integers().between(2, 5).flatMap { n ->
                    Arbitraries.integers().between(0, n - 1).flatMap { bad ->
                        missingText().map { badExplanation ->
                            question(
                                stem,
                                (0 until n).map {
                                    option(ids[it], it == 0, if (it == bad) badExplanation else "why ${ids[it]}")
                                },
                            )
                        }
                    }
                }
            }
        return Arbitraries.oneOf(noStem, fewOptions, missingExplanation)
    }

    @Property(tries = 200)
    fun `incomplete proposals are INVALID_ARGUMENTS with zero review port calls`(
        @ForAll("incompleteArguments") arguments: Map<String, Any?>,
    ) {
        val port = RecordingReviewPort()
        val handler = RevalidateCorrectedQuestionHandler(ReviewQuestionUseCase(port))

        val result = handler.handle(arguments)

        assertEquals(mapOf("status" to "FAILED", "reason" to "INVALID_ARGUMENTS"), result)
        assertEquals(0, port.calls)
    }
}
