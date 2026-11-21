package nl.vintik.examspector.agent.domain.model

import kotlinx.serialization.json.Json
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class InspectionReportTest {

    private val base64Url = Regex("^[A-Za-z0-9_-]{22}$")

    private val original = QuestionUnderReview(
        stem = "Which?",
        options = listOf(
            QuestionOption("a", "A", isCorrect = true),
            QuestionOption("b", "B", isCorrect = false),
        ),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )

    @Test
    fun `given generated proposal ids when inspecting then each is 22 base64url characters and distinct`() {
        val ids = List(200) { ProposalId.generate() }
        assertTrue(ids.all { base64Url.matches(it.value) })
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun `given a deterministic byte source when generating then 16 bytes are encoded without padding`() {
        val id = ProposalId.generate { ByteArray(16) { 0xFF.toByte() } }
        assertEquals("_____________________w", id.value)
    }

    @Test
    fun `given a byte source of the wrong size when generating then it is rejected`() {
        assertFailsWith<IllegalArgumentException> { ProposalId.generate { ByteArray(8) } }
    }

    @Test
    fun `given the security finding kinds when listing then exactly the five specified kinds exist`() {
        assertEquals(
            setOf(
                "PROMPT_ATTACK_DETECTED",
                "SENSITIVE_OUTPUT_DETECTED",
                "SENSITIVE_OUTPUT_WITHHELD",
                "SCREENING_UNAVAILABLE",
                "FREE_TEXT_TRUNCATED",
            ),
            SecurityFindingKind.entries.map { it.name }.toSet(),
        )
    }

    @Test
    fun `given a blank source when constructing a security finding then it is rejected`() {
        assertFailsWith<IllegalArgumentException> { SecurityFinding(SecurityFindingKind.PROMPT_ATTACK_DETECTED, " ") }
    }

    @Test
    fun `given a full report when round-tripping through JSON then it is equal and carries the specified fields`() {
        val change = QuestionChange("stem", "reworded", "was ambiguous")
        val report = InspectionReport(
            verdict = RepairVerdict.UNRESOLVED,
            review = null,
            original = original,
            proposal = null,
            diff = QuestionDiff(listOf(change)),
            changes = listOf(change),
            unresolvedFindings = listOf(Finding(null, "f", resolved = false, reason = "r")),
            securityFindings = listOf(SecurityFinding(SecurityFindingKind.PROMPT_ATTACK_DETECTED, "chunk:2")),
            attempts = 2,
        )
        val json = Json { encodeDefaults = true }.encodeToString(report)
        assertEquals(report, Json.decodeFromString<InspectionReport>(json))
        listOf("verdict", "original", "diff", "changes", "unresolvedFindings", "securityFindings", "attempts")
            .forEach { assertTrue(json.contains("\"$it\""), it) }
    }

    @Test
    fun `given negative attempts when constructing a report then it is rejected`() {
        assertFailsWith<IllegalArgumentException> {
            InspectionReport(verdict = RepairVerdict.REVIEW_ONLY, review = null, original = original, attempts = -1)
        }
    }
}
