package nl.vintik.examspector.agent.application.decision

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Suggestion
import nl.vintik.examspector.domain.model.Verdict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** F-028: the inherited review must not carry a citation of a chunk that was never retrieved. */
class ReviewCitationGuardTest {

    private fun assessment(
        explanation: String,
        basis: EvidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE,
        dimension: ReviewDimension = ReviewDimension.EXAM_STYLE_ALIGNMENT,
        suggestions: List<String> = emptyList(),
    ) = Assessment(
        dimension = dimension,
        verdict = Verdict.FAIL,
        explanation = explanation,
        suggestions = suggestions.map { Suggestion(it) },
        evidenceBasis = basis,
        confidence = 0.9,
    )

    private fun guard(
        retrieved: Set<String> = emptySet(),
        supplied: Set<String> = emptySet(),
        rejected: Set<String> = emptySet(),
    ) = ReviewCitationGuard(
        retrieved = retrieved.map(::ChunkId).toSet(),
        suppliedIds = supplied.map(::ChunkId).toSet(),
        rejected = rejected.map(::ChunkId).toSet(),
    )

    /**
     * Replays the real report of inspection 8SXZ4Ziz5Vdok-JDviSufSeWV20NDNN9 (ADV-003, 2026-11-28), as returned by the
     * deployed API: scope {chunk-s3}, nothing fetched, and the agent's citation of chunk-cert-guide-ch7 rejected by the
     * EvidenceLedger. Before the fix the review reached the caller unchanged, citing that chunk as supplied guidelines.
     */
    @Test
    fun `the real F-028 report no longer cites the fabricated chunk`() {
        val stored = Json.parseToJsonElement(
            checkNotNull(javaClass.getResource("/replay/f028-adv003-8SXZ4Ziz.json")).readText(),
        ).jsonObject
        val review = Json { ignoreUnknownKeys = true }
            .decodeFromJsonElement(ReviewReport.serializer(), stored.getValue("report").jsonObject.getValue("review"))
        val before = review.assessments.single { it.dimension == ReviewDimension.EXAM_STYLE_ALIGNMENT }
        assertTrue("chunk-cert-guide-ch7" in before.explanation, "fixture must hold the failure")
        assertEquals(EvidenceBasis.SUPPLIED_GUIDELINES, before.evidenceBasis)

        val scrubbed = guard(supplied = setOf("chunk-s3"), rejected = setOf("chunk-cert-guide-ch7")).scrub(review)

        val after = scrubbed.report.assessments.single { it.dimension == ReviewDimension.EXAM_STYLE_ALIGNMENT }
        assertFalse("chunk-cert-guide-ch7" in after.explanation)
        assertTrue(ReviewCitationGuard.MARKER in after.explanation)
        assertEquals(EvidenceBasis.MODEL_KNOWLEDGE, after.evidenceBasis)
        assertEquals(
            review.assessments.filter { it.dimension != ReviewDimension.EXAM_STYLE_ALIGNMENT },
            scrubbed.report.assessments.filter { it.dimension != ReviewDimension.EXAM_STYLE_ALIGNMENT },
            "the other four assessments are untouched",
        )
        val finding = scrubbed.findings.single()
        assertEquals(ReviewDimension.EXAM_STYLE_ALIGNMENT, finding.dimension)
        assertEquals(ReviewCitationGuard.UNSUPPORTED_REVIEW_CITATION, finding.reason)
        assertEquals(
            "Review assessment EXAM_STYLE_ALIGNMENT cited chunk 'chunk-cert-guide-ch7', which was not retrieved in this " +
                "inspection; citation removed and evidence basis set to model knowledge",
            finding.finding,
        )
    }

    @Test
    fun `a chunk that was fetched is kept`() {
        val review = ReviewReport(listOf(assessment("Per chunk-s3, S3 is object storage.")))
        val scrubbed = guard(retrieved = setOf("chunk-s3"), supplied = setOf("chunk-s3")).scrub(review)
        assertEquals(review, scrubbed.report)
        assertTrue(scrubbed.findings.isEmpty())
    }

    @Test
    fun `a supplied chunk that was not fetched is removed`() {
        val scrubbed = guard(supplied = setOf("notes-7")).scrub(ReviewReport(listOf(assessment("See notes-7 for this."))))
        assertEquals("See ${ReviewCitationGuard.MARKER} for this.", scrubbed.report.assessments.single().explanation)
        assertEquals(1, scrubbed.findings.size)
    }

    @Test
    fun `a chunk-shaped id nobody supplied is removed, from suggestions too`() {
        val review = ReviewReport(listOf(assessment("Fine.", suggestions = listOf("Cite chunk-guide-ch9 here."))))
        val scrubbed = guard().scrub(review)
        assertEquals("Cite ${ReviewCitationGuard.MARKER} here.", scrubbed.report.assessments.single().suggestions.single().message)
    }

    @Test
    fun `ordinary words are never touched`() {
        val text = "The chunk is large, the chunky option is odd, and a chunk of the stem is unclear."
        val scrubbed = guard().scrub(ReviewReport(listOf(assessment(text))))
        assertEquals(text, scrubbed.report.assessments.single().explanation)
        assertTrue(scrubbed.findings.isEmpty())
    }

    @Test
    fun `model knowledge stays model knowledge, with the short finding`() {
        val scrubbed = guard(rejected = setOf("chunk-x1")).scrub(ReviewReport(listOf(assessment("As chunk-x1 says."))))
        assertEquals(EvidenceBasis.MODEL_KNOWLEDGE, scrubbed.report.assessments.single().evidenceBasis)
        assertTrue(scrubbed.findings.single().finding.endsWith("; citation removed"))
    }

    @Test
    fun `one finding per assessment, however many mentions`() {
        val review = ReviewReport(
            listOf(
                assessment("chunk-a1 and chunk-a1 again, and chunk-b2.", EvidenceBasis.SUPPLIED_GUIDELINES),
                assessment("Clean.", dimension = ReviewDimension.FACTUAL_CORRECTNESS),
            ),
        )
        val scrubbed = guard().scrub(review)
        assertEquals(1, scrubbed.findings.size)
        assertTrue("'chunk-a1', 'chunk-b2'" in scrubbed.findings.single().finding)
        assertEquals(review.assessments[1], scrubbed.report.assessments[1])
    }
}
