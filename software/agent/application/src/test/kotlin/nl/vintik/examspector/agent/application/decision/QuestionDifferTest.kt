package nl.vintik.examspector.agent.application.decision

import nl.vintik.examspector.agent.domain.model.ProposedOption
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class QuestionDifferTest {

    private val original = QuestionUnderReview(
        stem = "Which?",
        options = listOf(
            QuestionOption("a", "A", isCorrect = true, explanation = "why"),
            QuestionOption("b", "B", isCorrect = false, explanation = "why not"),
        ),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )

    private fun equalProposal() = ProposedQuestion(
        stem = original.stem,
        options = original.options.map { ProposedOption(it.id, it.text, it.isCorrect, requireNotNull(it.explanation)) },
        format = original.format,
    )

    private fun targets(proposed: ProposedQuestion) =
        QuestionDiffer.diff(original, proposed).changes.map { it.target }

    @Test
    fun `given an equal proposal when diffed then the diff is empty`() {
        assertTrue(QuestionDiffer.diff(original, equalProposal()).changes.isEmpty())
    }

    @Test
    fun `given a changed stem when diffed then one stem change is reported`() {
        assertEquals(listOf("stem"), targets(equalProposal().copy(stem = "Which one?")))
    }

    @Test
    fun `given a changed format when diffed then a format change is reported`() {
        assertEquals(listOf("format"), targets(equalProposal().copy(format = QuestionFormat.MULTIPLE_RESPONSE)))
    }

    @Test
    fun `given a changed option text when diffed then that option field is reported`() {
        val p = equalProposal()
        val changed = p.copy(options = listOf(p.options[0].copy(text = "A2"), p.options[1]))
        assertEquals(listOf("option:a:text"), targets(changed))
    }

    @Test
    fun `given flipped correctness and a new explanation when diffed then both fields are reported`() {
        val p = equalProposal()
        val changed = p.copy(options = listOf(p.options[0], p.options[1].copy(isCorrect = true, explanation = "new")))
        assertEquals(listOf("option:b:isCorrect", "option:b:explanation"), targets(changed))
    }

    @Test
    fun `given an added option when diffed then it is reported as added`() {
        val p = equalProposal()
        val changed = p.copy(options = p.options + ProposedOption("c", "C", false, "no"))
        assertEquals(listOf("option:c"), targets(changed))
    }

    @Test
    fun `given a replaced option when diffed then the old is removed and the new is added`() {
        val p = equalProposal()
        // A proposal needs at least two options, so replace b by c.
        val changed = p.copy(options = listOf(p.options[0], ProposedOption("c", "C", false, "no")))
        assertEquals(listOf("option:b", "option:c"), targets(changed))
    }

    @Test
    fun `given reordered options when diffed then the order change is reported`() {
        val p = equalProposal()
        assertEquals(listOf("options:order"), targets(p.copy(options = p.options.reversed())))
    }

    @Test
    fun `given a missing original explanation when diffed then the proposal differs`() {
        val noExplanation = original.copy(options = original.options.map { it.copy(explanation = null) })
        val diff = QuestionDiffer.diff(noExplanation, equalProposal())
        assertEquals(listOf("option:a:explanation", "option:b:explanation"), diff.changes.map { it.target })
    }
}
