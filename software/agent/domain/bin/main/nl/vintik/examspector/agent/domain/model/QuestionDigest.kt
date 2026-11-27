package nl.vintik.examspector.agent.domain.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionUnderReview
import java.security.MessageDigest

/**
 * SHA-256 over the canonical JSON of a question: 64 lowercase hex characters.
 *
 * The encoding has a fixed field order (`stem`, `format`, `options`; each option `id`, `text`,
 * `isCorrect`, `explanation`) and keeps options in submitted order, so equal questions always give
 * equal digests and any change gives a different one. The exam context is not part of the digest.
 * Pure: no I/O, no clock, no randomness.
 */
@JvmInline
@Serializable
value class QuestionDigest(val value: String) {
    init {
        require(value.length == HEX_LENGTH && value.all { it in '0'..'9' || it in 'a'..'f' }) {
            "QuestionDigest must be $HEX_LENGTH lowercase hex characters"
        }
    }

    companion object {
        private const val HEX_LENGTH = 64

        fun of(question: QuestionUnderReview): QuestionDigest =
            QuestionDigest(sha256Hex(canonicalJson(question)))

        fun of(question: ProposedQuestion): QuestionDigest =
            QuestionDigest(sha256Hex(canonicalJson(question)))

        fun canonicalJson(question: QuestionUnderReview): String = canonical(
            stem = question.stem,
            format = question.format,
            options = question.options.map { CanonicalOption(it.id, it.text, it.isCorrect, it.explanation) },
        )

        fun canonicalJson(question: ProposedQuestion): String = canonical(
            stem = question.stem,
            format = question.format,
            options = question.options.map { CanonicalOption(it.id, it.text, it.isCorrect, it.explanation) },
        )

        fun sha256Hex(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        private class CanonicalOption(
            val id: String,
            val text: String,
            val isCorrect: Boolean,
            val explanation: String?,
        )

        // JsonObject keeps insertion order, which is what fixes the field order.
        private fun canonical(stem: String, format: QuestionFormat, options: List<CanonicalOption>): String =
            JsonObject(
                linkedMapOf(
                    "stem" to JsonPrimitive(stem),
                    "format" to JsonPrimitive(format.name),
                    "options" to JsonArray(
                        options.map {
                            JsonObject(
                                linkedMapOf(
                                    "id" to JsonPrimitive(it.id),
                                    "text" to JsonPrimitive(it.text),
                                    "isCorrect" to JsonPrimitive(it.isCorrect),
                                    "explanation" to (it.explanation?.let(::JsonPrimitive) ?: JsonNull),
                                ),
                            )
                        },
                    ),
                ),
            ).toString()
    }
}
