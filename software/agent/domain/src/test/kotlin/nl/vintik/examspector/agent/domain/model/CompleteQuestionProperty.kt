package nl.vintik.examspector.agent.domain.model

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.examspector.domain.model.QuestionFormat
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Property: a proposal is always a complete question, never a patch.
 *
 * **Validates: Requirements 4.2**
 */
class CompleteQuestionProperty {

    private val json = Json

    private fun text(): Arbitrary<String> =
        Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(20)

    @Provide
    fun questions(): Arbitrary<ProposedQuestion> {
        val option = Combinators.combine(text(), text(), Arbitraries.of(true, false), text())
            .`as` { id, t, c, e -> ProposedOption(id, t, c, e) }
        return Combinators.combine(
            text(),
            option.list().ofMinSize(ProposedQuestion.MIN_OPTIONS).ofMaxSize(6),
            Arbitraries.of(QuestionFormat.entries),
        ).`as` { stem, options, format -> ProposedQuestion(stem, options, format) }
    }

    @Property(tries = 200)
    fun `every generated proposal is a complete question`(@ForAll("questions") q: ProposedQuestion) {
        assertTrue(q.stem.isNotBlank())
        assertTrue(q.options.size >= 2)
        assertTrue(q.options.all { it.explanation.isNotBlank() })
        assertTrue(QuestionFormat.entries.contains(q.format))
    }

    @Property(tries = 200)
    fun `dropping stem, options, format or any option explanation never decodes`(
        @ForAll("questions") q: ProposedQuestion,
        @ForAll("dropChoice") drop: Int,
    ) {
        val full = json.encodeToJsonElement(ProposedQuestion.serializer(), q).jsonObject
        val partial: JsonObject = when (drop) {
            0 -> JsonObject(full - "stem")
            1 -> JsonObject(full - "options")
            2 -> JsonObject(full - "format")
            else -> {
                val index = (drop - 3) % q.options.size
                val options = full.getValue("options").jsonArray.mapIndexed { i, el ->
                    if (i == index) JsonObject(el.jsonObject - "explanation") else el
                }
                buildJsonObject { full.forEach { (k, v) -> put(k, if (k == "options") JsonArray(options) else v) } }
            }
        }
        assertFailsWith<SerializationException> {
            json.decodeFromJsonElement(ProposedQuestion.serializer(), partial)
        }
    }

    @Provide
    fun dropChoice(): Arbitrary<Int> = Arbitraries.integers().between(0, 20)

    @Property(tries = 100)
    fun `blank stem, too few options or blank explanation cannot be constructed`(
        @ForAll("questions") q: ProposedQuestion,
    ) {
        assertFailsWith<IllegalArgumentException> { q.copy(stem = " ") }
        assertFailsWith<IllegalArgumentException> { q.copy(options = q.options.take(1)) }
        assertFailsWith<IllegalArgumentException> { q.options.first().copy(explanation = " ") }
    }

    @Property(tries = 100)
    fun `a complete question survives an encode-decode round trip`(@ForAll("questions") q: ProposedQuestion) {
        assertEquals(q, json.decodeFromString<ProposedQuestion>(json.encodeToString(q)))
    }
}
