package nl.vintik.examspector.agent.application.decision

import nl.vintik.examspector.agent.domain.model.ChunkId
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReviewScopeTest {
    private val a = ChunkId("chunk-a")
    private val b = ChunkId("chunk-b")

    @Test
    fun `in-scope chunk id is contained`() {
        assertTrue(ReviewScope(setOf(a, b)).contains(a))
    }

    @Test
    fun `out-of-scope chunk id is not contained`() {
        assertFalse(ReviewScope(setOf(a)).contains(b))
    }

    @Test
    fun `empty scope contains nothing`() {
        assertFalse(ReviewScope(emptySet()).contains(a))
    }

    @Test
    fun `scope of a different inspection is not consulted`() {
        val inspectionOne = ReviewScope(setOf(a))
        val inspectionTwo = ReviewScope(setOf(b))
        assertTrue(inspectionOne.contains(a))
        assertFalse(inspectionOne.contains(b))
        assertTrue(inspectionTwo.contains(b))
        assertFalse(inspectionTwo.contains(a))
    }

    @Test
    fun `later mutation of the supplied set does not widen the scope`() {
        val source = mutableSetOf(a)
        val scope = ReviewScope(source)
        source.add(b)
        assertFalse(scope.contains(b))
    }
}
