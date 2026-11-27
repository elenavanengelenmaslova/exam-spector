package nl.vintik.examspector.agent.domain.model
import kotlinx.serialization.Serializable
import nl.vintik.examspector.domain.model.ReviewDimension

/** One recorded problem, with its dimension and why it is or is not resolved (Req 4). */
@Serializable
data class Finding(
    val dimension: ReviewDimension?,
    val finding: String,
    val resolved: Boolean,
    val reason: String,
)
