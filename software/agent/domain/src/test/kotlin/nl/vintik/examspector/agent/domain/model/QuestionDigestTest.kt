package nl.vintik.examspector.agent.domain.model

import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class QuestionDigestTest {

    private val original = QuestionUnderReview(
        stem = "Which?",
        options = listOf(
            QuestionOption("a", "A", isCorrect = true, explanation = "why"),
            QuestionOption("b", "B", isCorrect = false, explanation = "why not"),
        ),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )

    private val proposed = ProposedQuestion(
        stem = "Which?",
        options = listOf(
            ProposedOption("a", "A", isCorrect = true, explanation = "why"),
            ProposedOption("b", "B", isCorrect = false, explanation = "why not"),
        ),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )

    @Test
    fun `given a question when digested then the value is 64 lowercase hex characters`() {
        val digest = QuestionDigest.of(original)
        assertEquals(64, digest.value.length)
        assertTrue(digest.value.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun `given the same question twice when digested then the digests are equal`() {
        assertEquals(QuestionDigest.of(original), QuestionDigest.of(original.copy()))
    }

    @Test
    fun `given an original and an equal proposal when digested then the digests are equal`() {
        assertEquals(QuestionDigest.of(original), QuestionDigest.of(proposed))
    }

    @Test
    fun `given the canonical encoding when hashed then it matches a known SHA-256 vector`() {
        val canonical = QuestionDigest.canonicalJson(original)
        assertEquals(
            """{"stem":"Which?","format":"MULTIPLE_CHOICE","options":[""" +
                """{"id":"a","text":"A","isCorrect":true,"explanation":"why"},""" +
                """{"id":"b","text":"B","isCorrect":false,"explanation":"why not"}]}""",
            canonical,
        )
        assertEquals(QuestionDigest.sha256Hex(canonical), QuestionDigest.of(original).value)
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            QuestionDigest.sha256Hex(""),
        )
    }

    @Test
    fun `given reordered options when digested then the digest differs`() {
        val reordered = original.copy(options = original.options.reversed())
        assertNotEquals(QuestionDigest.of(original), QuestionDigest.of(reordered))
    }

    @Test
    fun `given any single field changed when digested then the digest differs`() {
        val base = QuestionDigest.of(original)
        assertNotEquals(base, QuestionDigest.of(original.copy(stem = "Which one?")))
        assertNotEquals(base, QuestionDigest.of(original.copy(format = QuestionFormat.MULTIPLE_RESPONSE)))
        val flipped = original.options.mapIndexed { i, o -> if (i == 1) o.copy(isCorrect = true) else o }
        assertNotEquals(base, QuestionDigest.of(original.copy(options = flipped)))
        val noExplanation = original.options.mapIndexed { i, o -> if (i == 0) o.copy(explanation = null) else o }
        assertNotEquals(base, QuestionDigest.of(original.copy(options = noExplanation)))
    }

    @Test
    fun `given characters that need escaping when digested then the encoding stays unambiguous`() {
        val tricky = original.copy(stem = "He said \"hi\"\n\\")
        assertNotEquals(QuestionDigest.of(original), QuestionDigest.of(tricky))
        assertEquals(QuestionDigest.of(tricky), QuestionDigest.of(tricky.copy()))
    }

    @Test
    fun `given a malformed digest value when constructing then it is rejected`() {
        assertFailsWith<IllegalArgumentException> { QuestionDigest("abc") }
        assertFailsWith<IllegalArgumentException> { QuestionDigest("G".repeat(64)) }
        assertFailsWith<IllegalArgumentException> { QuestionDigest("A".repeat(64)) }
    }
}
