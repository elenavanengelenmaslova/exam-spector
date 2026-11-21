package nl.vintik.examspector.agent.domain.model

import kotlinx.serialization.json.Json
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.rule.StructuralValidation
import nl.vintik.examspector.domain.rule.StructuralViolation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class RepairModelTest {

    private val option = ProposedOption("a", "Text", isCorrect = true, explanation = "Because")

    private fun question() = ProposedQuestion(
        stem = "Which?",
        options = listOf(option, option.copy(id = "b", text = "Other", isCorrect = false)),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )

    @Test
    fun `given blank stem when constructing then it is rejected`() {
        assertFailsWith<IllegalArgumentException> { question().copy(stem = " ") }
    }

    @Test
    fun `given one option when constructing then it is rejected`() {
        assertFailsWith<IllegalArgumentException> { question().copy(options = listOf(option)) }
    }

    @Test
    fun `given an option without explanation in JSON when decoding then it is rejected`() {
        val json = """{"stem":"S","format":"MULTIPLE_CHOICE","options":[
            {"id":"a","text":"t","isCorrect":true},{"id":"b","text":"u","isCorrect":false}]}"""
        assertFailsWith<Exception> { Json.decodeFromString<ProposedQuestion>(json) }
    }

    @Test
    fun `given a full proposal when round-tripping through JSON then it is equal`() {
        val proposal = RepairProposal(
            proposalId = ProposalId("p-1"),
            question = question(),
            diff = QuestionDiff(listOf(QuestionChange("stem", "reworded", "was ambiguous"))),
            citations = listOf(EvidenceCitation(ChunkId("c-1"), "claim")),
            revalidation = RevalidationResult(
                StructuralOutcome.Invalid(listOf(StructuralIssue(StructuralIssueCode.STEM_BLANK, "m"))),
                review = null,
                complete = false,
            ),
        )
        assertEquals(proposal, Json.decodeFromString<RepairProposal>(Json.encodeToString(proposal)))
    }

    @Test
    fun `given blank ids when constructing then they are rejected`() {
        assertFailsWith<IllegalArgumentException> { ChunkId("") }
        assertFailsWith<IllegalArgumentException> { ProposalId(" ") }
    }

    @Test
    fun `given inherited validation results when mapping then the outcome mirrors them`() {
        assertEquals(StructuralOutcome.Valid, StructuralOutcome.from(StructuralValidation.Valid))
        val invalid = StructuralValidation.Invalid(
            listOf(StructuralViolation(StructuralViolation.Code.DUPLICATE_OPTION_ID, "dup")),
        )
        val mapped = assertIs<StructuralOutcome.Invalid>(StructuralOutcome.from(invalid))
        assertEquals(StructuralIssueCode.DUPLICATE_OPTION_ID, mapped.violations.single().code)
    }

    @Test
    fun `given the inherited violation codes when comparing then the mirror enum has the same names`() {
        assertEquals(
            StructuralViolation.Code.entries.map { it.name },
            StructuralIssueCode.entries.map { it.name },
        )
    }

    @Test
    fun `given Invalid without violations when constructing then it is rejected`() {
        assertFailsWith<IllegalArgumentException> { StructuralOutcome.Invalid(emptyList()) }
    }
}
