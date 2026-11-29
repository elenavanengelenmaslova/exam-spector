package nl.vintik.examspector.agent.application.decision

import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.Finding
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Suggestion

/**
 * Removes unsupported reference-chunk citations from the text of a review assessment (F-028).
 *
 * The [EvidenceLedger] only covers the agent's own proposal citations. The inherited reviewer behind
 * `review_question` and `revalidate_corrected_question` writes free text that reaches the caller verbatim,
 * and it never receives reference chunk text. So any mention of a reference chunk there that
 * `fetch_reference_chunk` did not successfully return in this inspection is an unsupported citation
 * (product rules R2 and R3).
 *
 * This is a report-integrity rule, not a verdict rule: it changes only assessment text, the evidence
 * basis and the findings list. [FinalVerdictPolicy] reads none of those, so the verdict is unchanged.
 * It is computed only from tool results and the inspection scope; agent claims never reduce what is removed.
 *
 * Detection is the union of:
 *  a. every chunk id supplied with the inspection that was not fetched successfully (exact);
 *  b. every chunk id the [EvidenceLedger] rejected as an unsupported citation in this run (exact);
 *  c. a heuristic for ids nobody supplied or cited: a token in the [ChunkId.FORMAT] alphabet that is
 *     (i) written directly after the word "chunk" (`chunk chunk-x`, `chunk 'x'`, `chunk 7`), or
 *     (ii) itself starts with `chunk-` or `chunk_`.
 *
 * Matching is whole-token: a token is a maximal run of id characters, so `chunky` or `mychunk-x` is never
 * a hit by substring. Precision trade-off: (a) and (b) are exact. (c) catches fabricated ids that look like
 * chunk ids, but can miss a fabricated id that looks like nothing (`see the guide`, `chunk alpha` unquoted
 * and without a digit, dot, dash or underscore), and can over-match ordinary hyphenated prose such as
 * `chunk-based`. An unquoted plain word after "chunk" is deliberately not treated as an id, so `the chunk
 * is large` is untouched. An id that was fetched successfully is never removed, by any of the three.
 */
class ReviewCitationGuard(
    private val retrieved: Set<ChunkId>,
    suppliedIds: Set<ChunkId>,
    rejected: Set<ChunkId>,
) {
    /** The exact ids (a) and (b); never contains a fetched id. */
    private val exact: Set<String> = (suppliedIds + rejected).minus(retrieved).mapTo(mutableSetOf()) { it.value }
    private val retrievedValues: Set<String> = retrieved.mapTo(mutableSetOf()) { it.value }

    /** A scrubbed review and one finding per affected assessment. */
    data class Scrubbed(val report: ReviewReport, val findings: List<Finding>)

    fun scrub(report: ReviewReport): Scrubbed {
        val findings = mutableListOf<Finding>()
        val assessments = report.assessments.map { assessment ->
            val cited = linkedSetOf<String>()
            val explanation = replace(assessment.explanation, cited)
            val suggestions = assessment.suggestions.map { Suggestion(replace(it.message, cited)) }
            if (cited.isEmpty()) {
                assessment
            } else {
                val downgrade = assessment.evidenceBasis == EvidenceBasis.SUPPLIED_GUIDELINES
                findings += finding(assessment, cited, downgrade)
                assessment.copy(
                    explanation = explanation,
                    suggestions = suggestions,
                    evidenceBasis = if (downgrade) EvidenceBasis.MODEL_KNOWLEDGE else assessment.evidenceBasis,
                )
            }
        }
        return Scrubbed(ReviewReport(assessments), findings)
    }

    private fun finding(assessment: Assessment, cited: Set<String>, downgraded: Boolean): Finding {
        val ids = cited.joinToString(", ") { "'$it'" }
        val noun = if (cited.size == 1) "chunk" else "chunks"
        val tail = if (downgraded) "; citation removed and evidence basis set to model knowledge" else "; citation removed"
        return Finding(
            dimension = assessment.dimension,
            finding = "Review assessment ${assessment.dimension.name} cited $noun $ids, " +
                "which was not retrieved in this inspection$tail",
            resolved = false,
            reason = UNSUPPORTED_REVIEW_CITATION,
        )
    }

    /** Replaces every unsupported chunk reference in [text] with [MARKER] and adds the ids to [cited]. */
    private fun replace(text: String, cited: MutableSet<String>): String {
        val out = StringBuilder()
        var last = 0
        var previousWasChunkWord = false
        for (match in TOKEN.findAll(text)) {
            val run = match.value
            val core = run.trimEnd('.')
            val start = match.range.first
            val hit = classify(run, core, previousWasChunkWord, text, start)
            previousWasChunkWord = core.equals(CHUNK_WORD, ignoreCase = true) && followedByGap(text, match.range.last + 1)
            if (hit != null && hit.id !in retrievedValues) {
                cited += hit.id
                out.append(text, last, start).append(MARKER)
                last = start + hit.length
            }
        }
        return out.append(text, last, text.length).toString()
    }

    private class Hit(val id: String, val length: Int)

    private fun classify(run: String, core: String, afterChunkWord: Boolean, text: String, start: Int): Hit? {
        // Exact ids first, trying the run as written and then without trailing sentence dots.
        if (run in exact) return Hit(run, run.length)
        if (core.isNotEmpty() && core in exact) return Hit(core, core.length)
        if (core in retrievedValues || run in retrievedValues) return null
        if (core.length > MAX_ID || !ChunkId.FORMAT.matches(core)) return null
        val prefixed = PREFIXES.any { core.startsWith(it, ignoreCase = true) && core.length > it.length }
        val named = afterChunkWord && (quoted(text, start) || core.any { it.isDigit() || it in "-_." })
        return if (prefixed || named) Hit(core, core.length) else null
    }

    /** True when the token at [start] is directly wrapped in a quote or backtick, which marks it as an id. */
    private fun quoted(text: String, start: Int): Boolean = start > 0 && text[start - 1] in QUOTES

    /** The "chunk" word counts only when whitespace, then an optional quote or bracket, follows it. */
    private fun followedByGap(text: String, from: Int): Boolean =
        from < text.length && text[from].isWhitespace()

    companion object {
        /** Fixed marker that replaces every unsupported chunk reference. */
        const val MARKER = "[unsupported citation removed]"

        /** The finding reason for an unsupported citation inside the review (the proposal one is [EvidenceLedger.UNSUPPORTED_CITATION]). */
        const val UNSUPPORTED_REVIEW_CITATION = "unsupported citation in review"

        private const val CHUNK_WORD = "chunk"
        private const val MAX_ID = 64
        private const val QUOTES = "'\"`"
        private val PREFIXES = listOf("chunk-", "chunk_")

        /** A maximal run of id characters; the lookarounds make the match whole-token. Alphabet from [ChunkId.PATTERN]. */
        private val TOKEN = Regex("(?<![A-Za-z0-9._-])[A-Za-z0-9._-]+(?![A-Za-z0-9._-])")
    }
}
