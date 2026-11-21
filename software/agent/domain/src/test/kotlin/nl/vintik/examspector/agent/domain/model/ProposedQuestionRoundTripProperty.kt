package nl.vintik.examspector.agent.domain.model

import kotlinx.serialization.json.Json
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.examspector.domain.model.QuestionFormat
import kotlin.test.assertEquals

/** Validates: Requirement 4.6 — serialise then deserialise yields an equal ProposedQuestion. */
class ProposedQuestionRoundTripProperty {

    @Provide
    fun questions(): Arbitrary<ProposedQuestion> {
        val text = Arbitraries.strings().ofMinLength(1).ofMaxLength(20)
        val explanation = text.filter { it.isNotBlank() }
        val option = Combinators.combine(text, text, Arbitraries.of(true, false), explanation)
            .`as` { id, t, c, e -> ProposedOption(id, t, c, e) }
        return Combinators.combine(
            text.filter { it.isNotBlank() },
            option.list().ofMinSize(ProposedQuestion.MIN_OPTIONS).ofMaxSize(6),
            Arbitraries.of(QuestionFormat.entries),
        ).`as` { stem, options, format -> ProposedQuestion(stem, options, format) }
    }

    @Property
    fun `round trip preserves the question`(@ForAll("questions") question: ProposedQuestion) {
        assertEquals(question, Json.decodeFromString<ProposedQuestion>(Json.encodeToString(question)))
    }
}
