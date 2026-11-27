package nl.vintik.examspector.eval.calibration

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Loads and validates `calibration/examples.json` from the classpath. Decoding is strict. Reads files only. */
object CalibrationLoader {
    private const val RESOURCE = "calibration/examples.json"
    private val strictJson = Json { ignoreUnknownKeys = false }

    fun loadDefault(): CalibrationSet {
        val stream = CalibrationLoader::class.java.classLoader.getResourceAsStream(RESOURCE)
            ?: return CalibrationSet(emptyList(), listOf(CalibrationProblem(RESOURCE, "resource not found")))
        return parse(stream.use { it.readBytes().decodeToString() })
    }

    fun parse(text: String): CalibrationSet {
        val decoded = runCatching { strictJson.decodeFromString<CalibrationFile>(text) }
        val file = decoded.getOrElse { e ->
            val reason = if (e is SerializationException || e is IllegalArgumentException) e.message else e.toString()
            return CalibrationSet(emptyList(), listOf(CalibrationProblem(RESOURCE, "does not decode: ${reason?.lineSequence()?.firstOrNull()}")))
        }
        return CalibrationSet(file.examples, CalibrationValidator.validate(file.examples))
    }
}
