package nl.vintik.examspector.eval.judge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `judge-rubric-v2` (task 17.7): v1 plus four criteria the testing brief asks for as separate items. No judge model
 * is called. v1 must stay exactly as recorded: a rubric is immutable once it has been used to judge anything.
 */
class RubricV2Test {
    private val v1 = JudgeRubricLoader.load("v1")
    private val v2 = JudgeRubricLoader.load("v2")

    @Test
    fun `v2 loads and its recorded hash matches the file`() {
        assertEquals("judge-rubric-v2", v2.rubric.version)
        assertEquals(64, v2.fingerprint.sha256.length)
        assertTrue(v2.fingerprint.sha256 != v1.fingerprint.sha256)
    }

    @Test
    fun `v1 is unchanged - its hash is pinned here as well as in its sha256 file`() {
        assertEquals("2fc4c3ac64f8b1c7f135ad6a9548832d5b79e6375147b68c511a1a73a92ba860", v1.fingerprint.sha256)
        assertEquals(7, v1.rubric.criteria.size)
    }

    @Test
    fun `v2 keeps every v1 criterion verbatim and adds exactly the four new ones`() {
        val byId = v2.rubric.criteria.associateBy { it.id }
        v1.rubric.criteria.forEach { assertEquals(it, byId[it.id], "criterion ${it.id} must be carried over unchanged") }
        val added = v2.rubric.criteria.map { it.id } - v1.rubric.criteria.map { it.id }.toSet()
        assertEquals(
            listOf("FACTUALLY_CORRECT", "CLEAR_AND_UNAMBIGUOUS", "EXAM_STYLE_ALIGNED", "LEARNING_OBJECTIVE_PRESERVED"),
            added,
        )
    }

    @Test
    fun `every v2 criterion states what passes, what fails and what is borderline`() {
        v2.rubric.criteria.forEach {
            assertTrue(it.passWhen.isNotBlank() && it.failWhen.isNotBlank() && it.borderlineWhen.isNotBlank(), it.id)
            assertTrue(it.question.endsWith("?") || it.question.contains("?"), "${it.id} is asked as a specific question")
        }
    }

    @Test
    fun `the rating scale and aggregation are the same as v1, so v1 and v2 verdicts are comparable`() {
        assertEquals(v1.rubric.ratingScale, v2.rubric.ratingScale)
        assertEquals(v1.rubric.aggregation, v2.rubric.aggregation)
    }
}
