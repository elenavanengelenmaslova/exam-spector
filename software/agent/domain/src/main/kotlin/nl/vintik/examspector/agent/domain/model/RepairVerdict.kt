package nl.vintik.examspector.agent.domain.model
import kotlinx.serialization.Serializable

/** Final outcome of an inspection, computed in Kotlin from tool results (Req 4, 5). */
@Serializable
enum class RepairVerdict { REPAIRED, UNRESOLVED, REVIEW_ONLY }
