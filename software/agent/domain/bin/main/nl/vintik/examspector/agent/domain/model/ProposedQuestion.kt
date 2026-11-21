package nl.vintik.examspector.agent.domain.model

import kotlinx.serialization.Serializable
import nl.vintik.examspector.domain.model.QuestionFormat

/**
 * A complete corrected question, never a partial patch.
 *
 * The type makes a patch unrepresentable: a stem, at least [MIN_OPTIONS] options and an explanation
 * for every option are all required (Req 4.2). Construction by a deserialiser runs the same checks.
 */
@Serializable
data class ProposedQuestion(
    val stem: String,
    val options: List<ProposedOption>,
    val format: QuestionFormat,
) {
    init {
        require(stem.isNotBlank()) { "a proposed question needs a stem" }
        require(options.size >= MIN_OPTIONS) { "a proposed question needs at least $MIN_OPTIONS options" }
    }

    companion object {
        const val MIN_OPTIONS: Int = 2
    }
}

/** One option of a [ProposedQuestion]. Unlike the inherited option, the [explanation] is mandatory. */
@Serializable
data class ProposedOption(
    val id: String,
    val text: String,
    val isCorrect: Boolean,
    val explanation: String,
) {
    init {
        require(explanation.isNotBlank()) { "every proposed option needs an explanation" }
    }
}
