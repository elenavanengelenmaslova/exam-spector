package nl.vintik.examspector.eval.calibration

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

    fun fingerprint(ids: Collection<String>): String = sha256Hex(ids.sorted().joinToString("\n"))

    private fun hash(seed: String, value: String): String = sha256Hex("$seed:$value")

    private fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }
}
