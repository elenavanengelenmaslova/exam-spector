package nl.vintik.examspector.agent.domain.model

import kotlinx.serialization.Serializable

/** One explicit difference between the original question and the proposal, with its reason. */
@Serializable
data class QuestionChange(
    /** What was changed, e.g. `stem` or `option:b`. */
    val target: String,
    val what: String,
    val why: String,
)

/** The explicit list of differences between the original and the proposed question. */
@Serializable
data class QuestionDiff(
    val changes: List<QuestionChange>,
)
