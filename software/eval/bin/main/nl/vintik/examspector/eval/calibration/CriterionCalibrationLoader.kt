package nl.vintik.examspector.eval.calibration

import kotlinx.serialization.json.Json
import nl.vintik.examspector.eval.judge.JudgeRubric
import nl.vintik.examspector.eval.judge.JudgeRubricLoader

/**
 * Loads and validates `calibration/examples-v2.json` (schema 2, per-criterion labels) from the classpath. Decoding
 * is strict; the label rubric is loaded through [JudgeRubricLoader], so it is hash-checked. Reads files only.
 */
object CriterionCalibrationLoader {
    const val RESOURCE = "calibration/examples-v2.json"
    private val strictJson = Json { ignoreUnknownKeys = false }
    private val RUBRIC_VERSION = Regex("^judge-rubric-(v[0-9]+)$")

    fun loadDefault(): CriterionCalibrationSet {
        val stream = CriterionCalibrationLoader::class.java.classLoader.getResourceAsStream(RESOURCE)
            ?: return CriterionCalibrationSet(null, emptyList(), listOf(CalibrationProblem(RESOURCE, "resource not found")))
        return parse(stream.use { it.readBytes().decodeToString() })
    }

    fun parse(text: String): CriterionCalibrationSet {
        val file = runCatching { strictJson.decodeFromString<CriterionCalibrationFile>(text) }.getOrElse {
            return CriterionCalibrationSet(null, emptyList(), listOf(CalibrationProblem(RESOURCE, "does not decode: ${it.message?.lineSequence()?.firstOrNull()}")))
        }
        val (rubric, rubricProblem) = labelRubric(file.labelRubric)
        val problems = listOfNotNull(rubricProblem) + CriterionCalibrationValidator.validate(file, rubric)
        return CriterionCalibrationSet(rubric, file.examples, problems)
    }

    /** The rubric id (`v3`) of a rubric version (`judge-rubric-v3`), or null when the version is malformed. */
    fun rubricId(version: String): String? = RUBRIC_VERSION.matchEntire(version.trim())?.groupValues?.get(1)

    private fun labelRubric(version: String): Pair<JudgeRubric?, CalibrationProblem?> {
        val id = rubricId(version) ?: return null to CalibrationProblem("set", "labelRubric must look like judge-rubric-v3")
        return runCatching { JudgeRubricLoader.load(id).rubric }
            .fold({ it to null }, { null to CalibrationProblem("set", "labelRubric $version does not load: ${it.message}") })
    }
}
