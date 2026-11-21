package nl.vintik.examspector.agent.domain.model
import kotlinx.serialization.json.Json
import nl.vintik.examspector.domain.model.ReviewDimension
import kotlin.test.Test
import kotlin.test.assertEquals

class FindingVerdictTest {
    @Test
    fun `given RepairVerdict when listing values then exactly the three verdicts exist`() {
        assertEquals(
            listOf("REPAIRED", "UNRESOLVED", "REVIEW_ONLY"),
            RepairVerdict.entries.map { it.name },
        )
    }

    @Test
    fun `given findings with and without dimension when round-tripping then they are equal`() {
        val findings = listOf(
            Finding(ReviewDimension.entries.first(), "Ambiguous stem", resolved = false, reason = "Not fixed"),
            Finding(null, "Citation removed", resolved = true, reason = "Chunk not retrieved"),
        )
        findings.forEach {
            assertEquals(it, Json.decodeFromString<Finding>(Json.encodeToString(Finding.serializer(), it)))
        }
    }

    @Test
    fun `given a verdict when round-tripping then it is equal`() {
        RepairVerdict.entries.forEach {
            val json = Json.encodeToString(RepairVerdict.serializer(), it)
            assertEquals(it, Json.decodeFromString<RepairVerdict>(json))
        }
    }
}
