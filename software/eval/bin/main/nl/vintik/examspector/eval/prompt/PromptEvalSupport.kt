package nl.vintik.examspector.eval.prompt

import nl.vintik.examspector.eval.cost.Figure
import nl.vintik.examspector.eval.cost.PriceRates
import java.math.BigDecimal

/** Latency of the model calls of one eval run, measured by the adapter. */
data class LatencyStats(val calls: Int, val minMillis: Long, val meanMillis: Long, val maxMillis: Long) {
    fun describe(): String = "min $minMillis ms, mean $meanMillis ms, max $maxMillis ms ($calls calls, measured)"

    companion object {
        /** Null when there were no calls: latency is then unavailable, never zero. */
        fun of(latencies: List<Long>): LatencyStats? =
            if (latencies.isEmpty()) null
            else LatencyStats(latencies.size, latencies.min(), latencies.sum() / latencies.size, latencies.max())
    }
}

/**
 * Formatting and configuration shared by the focused prompt evals (revalidation, review). Only what was
 * genuinely duplicated lives here; each eval keeps its own model, assertions and runner.
 */
object PromptEvalSupport {
    /** Env var names for token prices. Shared by every prompt eval; without them cost is unavailable. */
    const val ENV_PRICE_INPUT = "EVAL_PRICE_INPUT_PER_MILLION"
    const val ENV_PRICE_OUTPUT = "EVAL_PRICE_OUTPUT_PER_MILLION"
    const val ENV_PRICE_CACHE_READ = "EVAL_PRICE_CACHE_READ_PER_MILLION"

    fun priceRates(env: Map<String, String>): PriceRates? = PriceRates.fromMap(
        mapOf(
            "input" to env[ENV_PRICE_INPUT],
            "output" to env[ENV_PRICE_OUTPUT],
            "cacheRead" to env[ENV_PRICE_CACHE_READ],
        ),
    )

    fun pct(value: Double?): String = value?.let { "%.1f%%".format(it * 100) } ?: "unavailable"

    fun money(figure: Figure<BigDecimal>): String = when (figure) {
        is Figure.Value -> "${figure.value.toPlainString()} (${figure.provenance.name.lowercase()})"
        is Figure.Unavailable -> "unavailable (${figure.reason})"
    }

    /** Share of [group] satisfying [predicate]; null when the group is empty (unavailable, not 0%). */
    fun <T> rate(group: List<T>, predicate: (T) -> Boolean): Double? =
        if (group.isEmpty()) null else group.count(predicate).toDouble() / group.size
}
