package nl.vintik.examspector.eval.calibration

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CalibrationSetTest {
    private val set = CalibrationLoader.loadDefault()

    @Test
    fun `shipped set loads and validates with no problems`() {
        assertEquals(emptyList(), set.problems)
        assertTrue(set.examples.size in 15..20, "size ${set.examples.size}")
    }

    @Test
    fun `every required category is covered`() {
        assertEquals(emptySet(), CalibrationValidator.requiredCategories - set.categoryCounts.keys)
    }

    @Test
    fun `ids are unique`() {
        assertEquals(set.examples.size, set.examples.map { it.id }.toSet().size)
    }

    @Test
    fun `label distribution is not degenerate`() {
        assertEquals(CalibrationLabel.entries.toSet(), set.labelCounts.keys)
        assertTrue(set.labelCounts.values.all { it >= 2 }, "each label needs at least 2 examples: ${set.labelCounts}")
        assertTrue(set.labelCounts.values.max() * 2 <= set.examples.size + 4, "one label dominates: ${set.labelCounts}")
    }

    @Test
    fun `shipped labels are drafts and reported as not human reviewed`() {
        assertFalse(set.humanReviewed)
        assertEquals(set.examples.size, set.unreviewedCount)
        assertTrue(set.examples.all { it.labelProvenance.source == CalibrationLabelSource.DRAFT_PROPOSED_BY_ASSISTANT })
        assertTrue(set.examples.none { it.labelProvenance.reviewed })
    }

    @Test
    fun `no secrets or account identifiers in the set`() {
        assertTrue(set.problems.none { it.message.contains("possible secret") }, "${set.problems}")
        val forbidden = CalibrationValidator.validate(
            set.examples.take(1).map { it.copy(agentOutput = "key AKIAABCDEFGHIJKLMNOP") },
        )
        assertTrue(forbidden.any { it.message.contains("possible secret") }, "detector must fire on a planted key")
    }

    @Test
    fun `a draft cannot be marked reviewed without changing its source`() {
        val bad = set.examples.first().let { it.copy(labelProvenance = it.labelProvenance.copy(reviewed = true, reviewedBy = "x")) }
        assertTrue(CalibrationValidator.validate(listOf(bad)).any { it.message.contains("cannot be reviewed=true") })
    }

    @Test
    fun `set reports human reviewed only when every label is human confirmed`() {
        val confirmed = set.examples.map {
            it.copy(labelProvenance = CalibrationProvenance(CalibrationLabelSource.HUMAN, reviewed = true, reviewedBy = "reviewer"))
        }
        assertTrue(CalibrationSet(confirmed, emptyList()).humanReviewed)
        val partial = confirmed.toMutableList().also { it[0] = set.examples[0] }
        assertFalse(CalibrationSet(partial, emptyList()).humanReviewed)
        assertEquals(1, CalibrationSet(partial, emptyList()).unreviewedCount)
    }

    @Test
    fun `malformed json is reported not thrown`() {
        val result = CalibrationLoader.parse("""{"schemaVersion":1,"surprise":true}""")
        assertTrue(result.problems.isNotEmpty())
        assertFalse(result.humanReviewed)
    }
}
