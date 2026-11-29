package nl.vintik.examspector.eval.calibration

import nl.vintik.examspector.eval.judge.JudgeCriterionLabel
import nl.vintik.examspector.eval.judge.JudgeLabel
import nl.vintik.examspector.eval.judge.JudgeVerdict
import java.security.MessageDigest

/**
 * Deterministic stratified planner. Used to generate `split.json` and, in tests, to prove the stored file is
 * exactly what the documented seed produces. No randomness source: order comes from SHA-256 of `seed:id`.
 *
 * Stratification: per label, `round(n * fraction)` examples (at least 1, at most n-1) go to held-out. Within a
 * label, examples are ranked by (position within their category, category hash, example hash), so held-out
 * picks spread across categories before taking a second example of any one category.
 */
object SplitPlanner {
    const val ALGORITHM = "per-label stratified, category round-robin, sha256(seed:id) ordering"
    const val DEFAULT_SEED = "examspector-calibration-split-v1"
    const val DEFAULT_FRACTION = 0.33

    fun plan(examples: List<CalibrationExample>, seed: String, fraction: Double): Map<String, SplitName> {
        require(fraction > 0.0 && fraction < 1.0) { "fraction must be in (0,1)" }
        val result = linkedMapOf<String, SplitName>()
        examples.groupBy { it.label }.toSortedMap().forEach { (_, group) ->
            val k = Math.round(group.size * fraction).toInt().coerceIn(1, maxOf(1, group.size - 1))
            val ranked = group
                .groupBy { it.category }
                .flatMap { (category, members) ->
                    members.sortedBy { hash(seed, it.id) }.mapIndexed { rank, e ->
                        Triple(rank, hash(seed, category.name), e)
                    }
                }
                .sortedWith(compareBy({ it.first }, { it.second }, { hash(seed, it.third.id) }))
                .map { it.third }
            ranked.forEachIndexed { i, e -> result[e.id] = if (i < k) SplitName.HELD_OUT else SplitName.CALIBRATION }
        }
        return result.toSortedMap()
    }

    const val V2_ALGORITHM =
        "schema 2: per derived-overall-label stratified, one unit per source question, source-run round-robin, sha256(seed:sourceQuestionId) ordering"
    const val V2_DEFAULT_SEED = "examspector-calibration-split-v2"

    /**
     * Split for the schema-2 set. The unit is the SOURCE QUESTION, not the example: every example of one
     * `sourceQuestionId` gets the same side, so the same question can never be in both splits (unique-source guard).
     *
     * A unit's stratum is the aggregate of its examples' derived overall labels (FAIL over BORDERLINE over PASS).
     * Per stratum, `round(n * fraction)` units (at least 1, at most n-1) go to held-out. Within a stratum, units are
     * ranked by (position within their source run, source-run hash, unit hash), so held-out picks spread across runs.
     * Examples must be validated first: a derived overall label is required.
     */
    fun planBySourceQuestion(
        examples: List<CriterionCalibrationExample>,
        seed: String = V2_DEFAULT_SEED,
        fraction: Double = DEFAULT_FRACTION,
    ): Map<String, SplitName> {
        require(fraction > 0.0 && fraction < 1.0) { "fraction must be in (0,1)" }
        val result = sortedMapOf<String, SplitName>()
        val units = examples.groupBy { it.sourceQuestionId }
        units.entries
            .groupBy { (_, members) -> stratumOf(members) }
            .toSortedMap()
            .forEach { (_, group) ->
                val k = Math.round(group.size * fraction).toInt().coerceIn(1, maxOf(1, group.size - 1))
                val ranked = group
                    .groupBy { (_, members) -> members.minOf { it.sourceRun } }
                    .flatMap { (run, members) ->
                        members.sortedBy { hash(seed, it.key) }.mapIndexed { rank, unit -> Triple(rank, hash(seed, run), unit) }
                    }
                    .sortedWith(compareBy({ it.first }, { it.second }, { hash(seed, it.third.key) }))
                    .map { it.third }
                ranked.forEachIndexed { i, (_, members) ->
                    members.forEach { result[it.id] = if (i < k) SplitName.HELD_OUT else SplitName.CALIBRATION }
                }
            }
        return result
    }

    fun fingerprint(ids: Collection<String>): String = sha256Hex(ids.sorted().joinToString("\n"))

    /** The stratum of one source question: the aggregate of its examples' derived overall labels. */
    internal fun stratumOf(members: List<CriterionCalibrationExample>): JudgeLabel =
        JudgeVerdict.aggregateLabels(
            members.map { JudgeCriterionLabel.of(requireNotNull(it.derivedOverall) { "example ${it.id} has no derived overall label" }) },
        )

    private fun hash(seed: String, value: String): String = sha256Hex("$seed:$value")

    private fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }
}
