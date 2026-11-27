package nl.vintik.examspector.eval.calibration

import kotlinx.serialization.json.Json

/** Loads `calibration/split.json` strictly and builds a [CalibrationSplit] from it. Reads files only. */
object SplitLoader {
    private const val RESOURCE = "calibration/split.json"
    private val strictJson = Json { ignoreUnknownKeys = false }

    fun loadDefault(set: CalibrationSet = CalibrationLoader.loadDefault()): SplitResult {
        val stream = SplitLoader::class.java.classLoader.getResourceAsStream(RESOURCE)
            ?: return SplitResult(null, listOf(SplitProblem(RESOURCE, "resource not found")))
        return parse(stream.use { it.readBytes().decodeToString() }, set)
    }

    fun parse(text: String, set: CalibrationSet): SplitResult {
        val file = runCatching { strictJson.decodeFromString<SplitFile>(text) }.getOrElse {
            return SplitResult(null, listOf(SplitProblem(RESOURCE, "does not decode: ${it.message?.lineSequence()?.firstOrNull()}")))
        }
        val problems = set.problems.map { SplitProblem(it.where, it.message) } + SplitValidator.validate(set.examples, file)
        if (problems.isNotEmpty()) return SplitResult(null, problems)
        return SplitResult(CalibrationSplit.from(set.examples, file), emptyList())
    }
}

data class SplitResult(val split: CalibrationSplit?, val problems: List<SplitProblem>)
