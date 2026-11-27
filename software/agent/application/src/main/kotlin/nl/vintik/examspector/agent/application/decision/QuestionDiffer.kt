package nl.vintik.examspector.agent.application.decision

import nl.vintik.examspector.agent.domain.model.ProposedOption
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.QuestionChange
import nl.vintik.examspector.agent.domain.model.QuestionDiff
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview

/**
 * Computes the explicit differences between the original and a proposal. Pure.
 *
 * The result is empty if and only if the proposal equals the original (stem, format, and every option
 * in order). The `why` of each change is left empty: only the agent can supply reasons, and its
 * change list is untrusted and compared separately.
 */
object QuestionDiffer {

    fun diff(original: QuestionUnderReview, proposed: ProposedQuestion): QuestionDiff {
        val changes = buildList {
            if (original.stem != proposed.stem) add(change("stem", "stem changed"))
            if (original.format != proposed.format) add(change("format", "format changed"))
            addAll(optionChanges(original.options, proposed.options))
        }
        // Duplicate option ids can hide a difference from the by-id comparison; the digest cannot be fooled.
        val hidden = changes.isEmpty() && QuestionDigest.of(original) != QuestionDigest.of(proposed)
        return QuestionDiff(if (hidden) listOf(change("options", "options changed")) else changes)
    }

    private fun optionChanges(original: List<QuestionOption>, proposed: List<ProposedOption>): List<QuestionChange> {
        val proposedById = proposed.associateBy { it.id }
        val originalIds = original.map { it.id }.toSet()
        val changes = mutableListOf<QuestionChange>()
        for (option in original) {
            val counterpart = proposedById[option.id]
            if (counterpart == null) {
                changes += change("option:${option.id}", "option removed")
                continue
            }
            if (option.text != counterpart.text) changes += change("option:${option.id}:text", "option text changed")
            if (option.isCorrect != counterpart.isCorrect) {
                changes += change("option:${option.id}:isCorrect", "option correctness changed")
            }
            if (option.explanation != counterpart.explanation) {
                changes += change("option:${option.id}:explanation", "option explanation changed")
            }
        }
        proposed.filter { it.id !in originalIds }.forEach { changes += change("option:${it.id}", "option added") }
        val commonOriginal = original.map { it.id }.filter { it in proposedById }
        val commonProposed = proposed.map { it.id }.filter { it in originalIds }
        if (commonOriginal != commonProposed) changes += change("options:order", "option order changed")
        return changes
    }

    private fun change(target: String, what: String) = QuestionChange(target = target, what = what, why = "")
}
