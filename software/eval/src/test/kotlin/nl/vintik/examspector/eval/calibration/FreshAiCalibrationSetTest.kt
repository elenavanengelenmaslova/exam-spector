package nl.vintik.examspector.eval.calibration

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The fresh AI-exam calibration set (CQ-37..CQ-44): loads cleanly and stays separate from v2. Local, no model. */
class FreshAiCalibrationSetTest {
    private fun load(): CriterionCalibrationSet {
        val text = checkNotNull(javaClass.classLoader.getResourceAsStream(FreshAiCalibration.RESOURCE)).use { it.readBytes().decodeToString() }
        return CriterionCalibrationLoader.parse(text)
    }

    @Test
    fun `the fresh set loads with no problems, eight Kiro-drafted examples, none owner-reviewed yet`() {
        val set = load()
        assertEquals(emptyList(), set.problems)
        assertEquals("judge-rubric-v3", set.labelRubric?.version)
        assertEquals((101..108).map { "CAL2-$it" }, set.examples.map { it.id })
        assertEquals((37..44).map { "CQ-$it" }, set.examples.map { it.sourceQuestionId })
        assertTrue(set.examples.all { it.source.startsWith("calq-20261201T160930Z/") })
        assertTrue(set.examples.all { it.provenance.draftedBy == LabelDraftedBy.ASSISTANT })
        assertEquals(0, set.ownerReviewedCount)
    }

    @Test
    fun `the fresh set shares no id and no source question with the frozen v2 set`() {
        val fresh = load().examples
        val v2 = CriterionCalibrationLoader.loadDefault().examples
        assertTrue((fresh.map { it.id } intersect v2.map { it.id }.toSet()).isEmpty())
        assertTrue((fresh.map { it.sourceQuestionId } intersect v2.map { it.sourceQuestionId }.toSet()).isEmpty())
    }
}
