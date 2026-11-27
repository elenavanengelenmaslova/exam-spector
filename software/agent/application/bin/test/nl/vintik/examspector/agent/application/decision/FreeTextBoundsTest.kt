package nl.vintik.examspector.agent.application.decision

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FreeTextBoundsTest {
    @Test
    fun `limits match Requirement 18_10`() {
        assertEquals(2000, FreeTextBounds.Field.STEM.maxChars)
        assertEquals(500, FreeTextBounds.Field.OPTION_TEXT.maxChars)
        assertEquals(1000, FreeTextBounds.Field.OPTION_EXPLANATION.maxChars)
        assertEquals(100, FreeTextBounds.Field.CHANGE_TARGET.maxChars)
        assertEquals(500, FreeTextBounds.Field.CHANGE_WHAT.maxChars)
        assertEquals(500, FreeTextBounds.Field.CHANGE_WHY.maxChars)
        assertEquals(500, FreeTextBounds.Field.AGENT_FINDING.maxChars)
    }

    @Test
    fun `text at the limit is unchanged and not reported`() {
        val text = "a".repeat(2000)
        val result = FreeTextBounds.bound(FreeTextBounds.Field.STEM, text)
        assertEquals(text, result.text)
        assertFalse(result.truncated)
        assertNull(result.truncation)
    }

    @Test
    fun `text one past the limit is truncated to the limit and the field is reported`() {
        val result = FreeTextBounds.bound(FreeTextBounds.Field.OPTION_TEXT, "b".repeat(501))
        assertEquals(500, result.text.length)
        assertTrue(result.truncated)
        assertEquals(FreeTextBounds.Field.OPTION_TEXT, result.truncation?.field)
        assertEquals(501, result.truncation?.originalLength)
    }

    @Test
    fun `truncation never splits a surrogate pair`() {
        val text = "a".repeat(499) + "\uD83D\uDE00" // emoji straddles the 500 boundary
        val result = FreeTextBounds.bound(FreeTextBounds.Field.CHANGE_WHAT, text)
        assertEquals(499, result.text.length)
        assertTrue(result.truncated)
    }

    @Test
    fun `each collection has its cap`() {
        assertEquals(10, FreeTextBounds.Collection.OPTIONS.maxItems)
        assertEquals(20, FreeTextBounds.Collection.CHANGES.maxItems)
        assertEquals(20, FreeTextBounds.Collection.AGENT_FINDINGS.maxItems)
    }

    @Test
    fun `list within its cap is unchanged`() {
        val result = FreeTextBounds.boundCount(FreeTextBounds.Collection.CHANGES, List(20) { it })
        assertEquals(20, result.items.size)
        assertNull(result.truncation)
    }

    @Test
    fun `list one past its cap keeps the first items and is reported`() {
        val result = FreeTextBounds.boundCount(FreeTextBounds.Collection.OPTIONS, List(11) { it })
        assertEquals(List(10) { it }, result.items)
        assertEquals(FreeTextBounds.Collection.OPTIONS, result.truncation?.collection)
        assertEquals(11, result.truncation?.originalCount)
    }
}
