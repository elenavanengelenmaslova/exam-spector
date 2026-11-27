package nl.vintik.examspector.eval.cost

import nl.vintik.examspector.eval.harness.EvaluationResult
import java.math.BigDecimal
import java.math.MathContext

/** Who incurred the usage. Agent cost is what production costs; judge cost is the price of measuring quality. */
enum class CostRole { AGENT, JUDGE }

/** How a figure was obtained. There is deliberately no "default" or "assumed" value. */
enum class Provenance { MEASURED, ESTIMATED }

/** Free-form phase tag, e.g. "review", "revalidation", "judge". */
@JvmInline
value class Phase(val name: String) {
    init {
        require(name.isNotBlank()) { "Phase must not be blank" }
    }
}

/**
 * Token usage of one model call. [cacheReadTokens] is null when the source did not report it; it is
 * counted separately from (and is not included in) [inputTokens].
 */
data class TokenUsage(
    val inputTokens: Long,
    val outputTokens: Long,
    val cacheReadTokens: Long? = null,
) {
    init {
        require(inputTokens >= 0 && outputTokens >= 0 && (cacheReadTokens ?: 0) >= 0) { "Token counts must be >= 0" }
    }
}

/**
 * Configurable price per million tokens. Nothing is hard-coded: rates come from the caller
 * (e.g. env/properties), and a missing rate means the cost is unavailable, never guessed.
 */
data class PriceRates(
    val inputPerMillion: BigDecimal,
    val outputPerMillion: BigDecimal,
    val cacheReadPerMillion: BigDecimal? = null,
) {
    companion object {
        /** Parses `input`, `output` and optional `cacheRead` keys; returns null if input/output are absent or invalid. */
        fun fromMap(values: Map<String, String?>): PriceRates? {
            fun num(key: String) = values[key]?.trim()?.takeIf { it.isNotEmpty() }?.toBigDecimalOrNull()?.takeIf { it.signum() >= 0 }
            val input = num("input") ?: return null
            val output = num("output") ?: return null
            return PriceRates(input, output, num("cacheRead"))
        }
    }
}

/** A figure that is measured, estimated, or honestly unavailable. */
sealed interface Figure<out T> {
    data class Value<T>(val value: T, val provenance: Provenance) : Figure<T>

    data class Unavailable(val reason: String) : Figure<Nothing>
}

/** Builds a record from an evaluator result; a result without token usage yields a record with no usage. */
fun EvaluationResult.toUsageRecord(role: CostRole, phase: Phase): UsageRecord = UsageRecord(
    role = role,
    phase = phase,
    usage = tokenUsage?.let { TokenUsage(it.inputTokens, it.outputTokens) },
)

/** One model call: who, in which phase, and its usage (null usage = the source reported none). */
data class UsageRecord(
    val role: CostRole,
    val phase: Phase,
    val usage: TokenUsage?,
    val usageProvenance: Provenance = Provenance.MEASURED,
    /** Cost reported directly by AWS for this call, if any; used in preference to pricing tokens. */
    val reportedCost: BigDecimal? = null,
)

/** Summary for a group of records. */
data class CostSummary(
    val calls: Int,
    val tokens: Figure<TokenUsage>,
    val cost: Figure<BigDecimal>,
)

/** Pure cost calculation. */
object CostCalculator {
    private val million = BigDecimal(1_000_000)

    fun price(record: UsageRecord, rates: PriceRates?): Figure<BigDecimal> {
        record.reportedCost?.let { return Figure.Value(it, Provenance.MEASURED) }
        val usage = record.usage ?: return Figure.Unavailable("token usage not reported")
        if (rates == null) return Figure.Unavailable("no price rates configured")
        val cache = usage.cacheReadTokens ?: 0
        if (cache > 0 && rates.cacheReadPerMillion == null) {
            return Figure.Unavailable("no cache-read rate configured")
        }
        val total = BigDecimal(usage.inputTokens).multiply(rates.inputPerMillion) +
            BigDecimal(usage.outputTokens).multiply(rates.outputPerMillion) +
            (rates.cacheReadPerMillion?.let { BigDecimal(cache).multiply(it) } ?: BigDecimal.ZERO)
        // Tokens are measured or estimated, but the price comes from configured rates: always an estimate.
        return Figure.Value(total.divide(million, MathContext.DECIMAL64), Provenance.ESTIMATED)
    }
}

/** Collects usage records and summarises them by role and phase. Thread-safe: all access is synchronised. */
class CostLedger(private val rates: PriceRates?) {
    private val records = mutableListOf<UsageRecord>()

    @Synchronized
    fun record(record: UsageRecord) {
        records += record
    }

    @Synchronized
    fun snapshot(): List<UsageRecord> = records.toList()

    fun summary(role: CostRole? = null, phase: Phase? = null): CostSummary =
        summarise(snapshot().filter { (role == null || it.role == role) && (phase == null || it.phase == phase) })

    fun byPhase(role: CostRole): Map<Phase, CostSummary> =
        snapshot().filter { it.role == role }.groupBy { it.phase }.mapValues { summarise(it.value) }

    private fun summarise(group: List<UsageRecord>): CostSummary {
        // An empty group is "nothing recorded", which is not a measured zero.
        if (group.isEmpty()) {
            val none = Figure.Unavailable("no calls recorded")
            return CostSummary(0, none, none)
        }
        val costs = group.map { CostCalculator.price(it, rates) }
        val cost: Figure<BigDecimal> = costs.firstNotNullOfOrNull { it as? Figure.Unavailable }
            ?: Figure.Value(
                costs.filterIsInstance<Figure.Value<BigDecimal>>().fold(BigDecimal.ZERO) { a, b -> a + b.value },
                if (costs.all { (it as Figure.Value).provenance == Provenance.MEASURED }) Provenance.MEASURED else Provenance.ESTIMATED,
            )
        return CostSummary(group.size, sumTokens(group), cost)
    }

    private fun sumTokens(group: List<UsageRecord>): Figure<TokenUsage> {
        if (group.isEmpty()) return Figure.Unavailable("no calls recorded")
        if (group.any { it.usage == null }) return Figure.Unavailable("token usage not reported for every call")
        val usages = group.map { it.usage!! }
        val cacheKnown = usages.all { it.cacheReadTokens != null }
        val tokens = TokenUsage(
            usages.sumOf { it.inputTokens },
            usages.sumOf { it.outputTokens },
            if (cacheKnown && usages.isNotEmpty()) usages.sumOf { it.cacheReadTokens!! } else null,
        )
        val provenance = if (group.all { it.usageProvenance == Provenance.MEASURED }) Provenance.MEASURED else Provenance.ESTIMATED
        return Figure.Value(tokens, provenance)
    }

    /** Agent total, judge total and combined total. The combined total is unavailable if either part is. */
    fun report(): CostReport {
        val agent = summary(CostRole.AGENT)
        val judge = summary(CostRole.JUDGE)
        val total = summary()
        return CostReport(agent, judge, total)
    }
}

data class CostReport(val agent: CostSummary, val judge: CostSummary, val total: CostSummary)
