package nl.vintik.examspector.eval.calibration

/**
 * The tuning side of the split. Rubric-iteration code must accept only this type: it has no reference to the
 * held-out examples, so tuning on held-out data is impossible by construction. [E] is the example type (the legacy
 * [CalibrationExample] or the schema-2 [CriterionCalibrationExample]).
 */
class TuningSet<E> internal constructor(val examples: List<E>)

/**
 * The held-out side. Its examples are private. The only way to read them is [measureOnce], the single final
 * measurement call; a second call throws. [toString] reveals nothing about the contents.
 */
class HeldOutSet<E> internal constructor(private val examples: List<E>) {
    private var consumed = false
    val size: Int get() = examples.size

    /** Runs the one final measurement. Throws if held-out data has already been measured on. */
    fun <T> measureOnce(measure: (List<E>) -> T): T {
        check(!consumed) { "held-out set already measured; a second look would turn it into tuning data" }
        consumed = true
        return measure(examples.toList())
    }

    override fun toString(): String = "HeldOutSet(size=$size, measured=$consumed)"
}

/**
 * A validated split of the legacy schema-1 set. [report] is metadata only (ids, labels, categories): it exposes no
 * example content. Legacy and retired from measurement (owner decision, 2026-11-28): no runner accepts it.
 */
class CalibrationSplit private constructor(
    val tuning: TuningSet<CalibrationExample>,
    val heldOut: HeldOutSet<CalibrationExample>,
    val report: SplitReport,
) {
    companion object {
        internal fun from(examples: List<CalibrationExample>, file: SplitFile): CalibrationSplit {
            val (held, tune) = examples.partition { file.assignments[it.id] == SplitName.HELD_OUT }
            val rows = examples.sortedBy { it.id }.map {
                SplitRow(it.id, requireNotNull(file.assignments[it.id]), it.label, it.category, it.humanReviewed)
            }
            return CalibrationSplit(TuningSet(tune), HeldOutSet(held), SplitReport(file.seed, file.heldOutFraction, rows))
        }
    }
}

data class SplitRow(
    val id: String,
    val split: SplitName,
    val label: CalibrationLabel,
    val category: CalibrationCategory,
    val humanReviewed: Boolean,
)

data class SplitReport(val seed: String, val heldOutFraction: Double, val rows: List<SplitRow>) {
    fun ids(split: SplitName): List<String> = rows.filter { it.split == split }.map { it.id }
    fun labelCounts(split: SplitName): Map<CalibrationLabel, Int> =
        rows.filter { it.split == split }.groupingBy { it.label }.eachCount()
    val unreviewedLabels: Int get() = rows.count { !it.humanReviewed }
    fun unreviewedLabels(split: SplitName): Int = rows.count { it.split == split && !it.humanReviewed }
    /** Categories with exactly one example: they sit on one side only and cannot be stratified. */
    val singleExampleCategories: List<CalibrationCategory>
        get() = rows.groupingBy { it.category }.eachCount().filterValues { it == 1 }.keys.sorted()

    fun render(): String = buildString {
        appendLine("seed=$seed heldOutFraction=$heldOutFraction")
        rows.forEach { appendLine("${it.id}  ${it.split}  ${it.label}  ${it.category}  humanReviewed=${it.humanReviewed}") }
        SplitName.entries.forEach {
            appendLine("$it: n=${ids(it).size} labels=${labelCounts(it)} unreviewedLabels=${unreviewedLabels(it)}")
        }
        appendLine("unreviewedLabels(total)=$unreviewedLabels of ${rows.size}")
        append("single-example categories: $singleExampleCategories")
    }
}
