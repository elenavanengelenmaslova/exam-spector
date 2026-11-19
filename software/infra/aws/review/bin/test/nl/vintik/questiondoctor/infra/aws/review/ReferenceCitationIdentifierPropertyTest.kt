package nl.vintik.questiondoctor.infra.aws.review

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.questiondoctor.domain.model.ExamContext
import nl.vintik.questiondoctor.domain.model.QuestionFormat
import nl.vintik.questiondoctor.domain.model.QuestionOption
import nl.vintik.questiondoctor.domain.model.QuestionUnderReview
import nl.vintik.questiondoctor.domain.model.ReviewDimension
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Property 12 for [PromptBuilderService.render] on [ReviewDimension.REFERENCE_MATERIAL_SUPPORT]:
 * **reference citations reference only supplied identifiers.**
 *
 * The design (section 3, "Reference identifiers") assigns each reference entry a *positional*
 * identifier `ref-1`, `ref-2`, … in supplied order and renders `[ref-N] <text>`. When more entries
 * are supplied than the server-owned `maxReferenceEntries`, the engine truncates to the first
 * `maxReferenceEntries` entries in supplied order, and the positional ids stay positional over the
 * *retained* set (Req 4.2). The model may cite only the ids that were rendered (Req 4.1/4.6).
 *
 * This is a deterministic, no-model structural check (bottom of the testing pyramid): it asserts the
 * identifier scheme the builder threads into the reference template without ever calling Bedrock. For
 * an arbitrary supplied-entry count (0 .. well over the cap) and an arbitrary `maxReferenceEntries`,
 * it asserts:
 *
 *  1. the rendered reference block contains exactly `min(suppliedCount, maxReferenceEntries)` entries;
 *  2. each retained entry i (1-based, in supplied order) is labelled `[ref-i]`;
 *  3. ids are positional over the retained/truncated set — exactly `ref-1 .. ref-N` with no gaps and
 *     nothing outside that set;
 *  4. entries supplied beyond `maxReferenceEntries` are absent from the rendered block.
 *
 * ## Strategy
 *
 * `maxReferenceEntries` is varied in [1, 30]. The supplied reference list is generated with a count
 * spanning 0 to comfortably over the cap, and each entry carries a unique sentinel
 * (`REF_MARKER_<index>`) so the test can verify which entries were retained vs. truncated and in what
 * order — independent of how the builder formats the surrounding text. The question itself is a fixed
 * structurally-valid MULTIPLE_CHOICE question; only the reference material and the cap vary. Bedrock is
 * never called (see testing-and-evals steering).
 *
 * Validates: Requirements 4.1, 4.2, 4.6
 */
class ReferenceCitationIdentifierPropertyTest {

    @Property(tries = 200)
    fun `rendered reference ids are positional over the retained, truncated set`(
        @ForAll("maxReferenceEntries") maxReferenceEntries: Int,
        @ForAll("referenceMaterial") referenceMaterial: List<String>,
    ) {
        val builder = PromptBuilderService(maxReferenceEntries = maxReferenceEntries)
        val question = questionWith(referenceMaterial)

        val user = builder.render(ReviewDimension.REFERENCE_MATERIAL_SUPPORT, question).user

        val suppliedCount = referenceMaterial.size
        val retainedCount = minOf(suppliedCount, maxReferenceEntries)

        // (1) + (3) The rendered ids are exactly ref-1 .. ref-N over the retained set: contiguous,
        //            starting at 1, with no gaps and nothing outside that range.
        val renderedIds = REF_ID.findAll(user).map { it.groupValues[1].toInt() }.toList()
        val expectedIds = (1..retainedCount).toList()
        assertEquals(
            expectedIds,
            renderedIds,
            "reference ids must be positional ref-1..ref-$retainedCount in order with no gaps " +
                "(supplied=$suppliedCount, cap=$maxReferenceEntries)",
        )

        // (2) + (4) Each retained entry i (1-based, supplied order) is labelled [ref-i] and paired with
        //           its own text; entries beyond the cap are absent.
        referenceMaterial.forEachIndexed { index, text ->
            val marker = markerOf(text)
            if (index < retainedCount) {
                assertTrue(
                    user.contains("[ref-${index + 1}] "),
                    "retained entry ${index + 1} must carry its positional label [ref-${index + 1}]",
                )
                assertTrue(
                    user.contains(marker),
                    "retained entry ${index + 1} ($marker) must appear in the rendered reference block",
                )
            } else {
                assertTrue(
                    !user.contains(marker),
                    "entry at supplied position ${index + 1} is beyond the cap " +
                        "($maxReferenceEntries) and must be truncated away ($marker absent)",
                )
            }
        }

        // No id beyond the retained set may appear (e.g. a stray [ref-(N+1)]).
        assertTrue(
            !user.contains("[ref-${retainedCount + 1}]"),
            "no identifier beyond the retained set ([ref-${retainedCount + 1}]) may be rendered",
        )
    }

    /** `maxReferenceEntries` varied across a realistic server-config range. */
    @Provide
    fun maxReferenceEntries(): Arbitrary<Int> = Arbitraries.integers().between(1, 30)

    /**
     * Reference lists whose size spans 0 to comfortably over the maximum cap (30), so both the
     * under-cap and truncation cases are exercised. Each entry carries a unique sentinel
     * `REF_MARKER_<index>` making retained/truncated entries individually identifiable regardless of
     * surrounding formatting.
     */
    @Provide
    fun referenceMaterial(): Arbitrary<List<String>> =
        Arbitraries.integers().between(0, 45).flatMap { size ->
            if (size == 0) {
                Arbitraries.just(emptyList())
            } else {
                Combinators.combine((0 until size).map { index -> entryArbitrary(index) })
                    .`as` { entries -> entries.toList() }
            }
        }

    /** One reference entry carrying a unique, non-blank sentinel for position [index]. */
    private fun entryArbitrary(index: Int): Arbitrary<String> =
        Arbitraries.strings().alpha().ofMinLength(0).ofMaxLength(20).map { suffix ->
            "${markerFor(index)} $suffix".trim()
        }

    private fun questionWith(referenceMaterial: List<String>): QuestionUnderReview =
        QuestionUnderReview(
            stem = "Which service runs foundation models?",
            format = QuestionFormat.MULTIPLE_CHOICE,
            options = listOf(
                QuestionOption(id = "A", text = "Amazon Bedrock", isCorrect = true),
                QuestionOption(id = "B", text = "Amazon Comprehend", isCorrect = false),
            ),
            examContext = ExamContext(referenceMaterial = referenceMaterial),
        )

    private fun markerFor(index: Int): String = "REF_MARKER_$index"

    /** Extract the sentinel prefix an entry was generated with. */
    private fun markerOf(entry: String): String = entry.substringBefore(" ")

    private companion object {
        /** Matches rendered positional identifiers `[ref-N]`, capturing N. */
        val REF_ID = Regex("""\[ref-(\d+)]""")
    }
}
