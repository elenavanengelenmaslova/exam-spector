package nl.vintik.questiondoctor.infra.aws.api.mapping

import nl.vintik.questiondoctor.domain.model.QuestionFormat
import nl.vintik.questiondoctor.infra.aws.api.dto.QuestionFormatDto
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Property 7: Question-format name mapping round-trips.
 *
 * For any [QuestionFormatDto] value, mapping it to the domain [QuestionFormat] via
 * [RequestMapper.toDomainFormat] and back via the inverse yields the original value, and the mapping is
 * a total bijection over the two values (both DTO values map to distinct domain values that cover the
 * domain enum). [RequestMapper.toDomainFormat] is `internal`, so this same-module test can call it
 * directly; it exposes no inverse, so the inverse is defined here (the authoritative reconciliation is
 * `SINGLE_ANSWER ⇄ MULTIPLE_CHOICE`, `MULTIPLE_ANSWER ⇄ MULTIPLE_RESPONSE`).
 *
 * The DTO enum has only two values, so jqwik covers it exhaustively; `tries = 200` is kept to satisfy
 * the ≥ 100-iteration convention. Pure mapping — runs on every build with no Bedrock calls.
 *
 * Validates: Requirements 2.1, 2.2
 */
class QuestionFormatRoundTripProperties {

    /** The inverse of [RequestMapper.toDomainFormat], defined here since the mapper exposes no inverse. */
    private fun toDtoFormat(format: QuestionFormat): QuestionFormatDto =
        when (format) {
            QuestionFormat.MULTIPLE_CHOICE -> QuestionFormatDto.SINGLE_ANSWER
            QuestionFormat.MULTIPLE_RESPONSE -> QuestionFormatDto.MULTIPLE_ANSWER
        }

    /** DTO → domain → DTO returns the original DTO value for either API format. */
    @Property(tries = 200)
    fun `mapping a format to the domain and back yields the original`(
        @ForAll("dtoFormats") dto: QuestionFormatDto,
    ) {
        val roundTripped = toDtoFormat(RequestMapper.toDomainFormat(dto))

        assertEquals(dto, roundTripped, "DTO -> domain -> DTO must return the original DTO value")
    }

    /** domain → DTO → domain returns the original domain value for either domain format. */
    @Property(tries = 200)
    fun `mapping a domain format to the DTO and back yields the original`(
        @ForAll("domainFormats") domain: QuestionFormat,
    ) {
        val roundTripped = RequestMapper.toDomainFormat(toDtoFormat(domain))

        assertEquals(domain, roundTripped, "domain -> DTO -> domain must return the original domain value")
    }

    /**
     * Bijectivity: the two DTO values map to two *distinct* domain values whose set is exactly the
     * whole domain enum — i.e. the mapping is injective and surjective (a total bijection).
     */
    @Test
    fun `the DTO to domain mapping is a total bijection over the two values`() {
        val mapped = QuestionFormatDto.entries.map { RequestMapper.toDomainFormat(it) }

        assertEquals(
            QuestionFormatDto.entries.size,
            mapped.toSet().size,
            "distinct DTO values must map to distinct domain values (injective)",
        )
        assertEquals(
            QuestionFormat.entries.toSet(),
            mapped.toSet(),
            "the two DTO values must cover every domain format (surjective)",
        )
        assertTrue(
            QuestionFormatDto.entries.size == QuestionFormat.entries.size,
            "a bijection requires the two enums to have the same number of values",
        )
    }

    /** Both API format values — jqwik covers these exhaustively. */
    @Provide
    fun dtoFormats(): Arbitrary<QuestionFormatDto> =
        Arbitraries.of(*QuestionFormatDto.entries.toTypedArray())

    /** Both domain format values — jqwik covers these exhaustively. */
    @Provide
    fun domainFormats(): Arbitrary<QuestionFormat> =
        Arbitraries.of(*QuestionFormat.entries.toTypedArray())
}
