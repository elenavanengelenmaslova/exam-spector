package nl.vintik.examspector.eval.scenario

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.extension
import kotlin.io.path.name
import kotlin.io.path.readText

/** A fixture file that could not be decoded, or decoded but broke a rule. */
data class FixtureProblem(val file: String, val message: String)

/** Result of loading every fixture: the valid scenarios and every problem found. */
data class FixtureLoadResult(val scenarios: List<Scenario>, val problems: List<FixtureProblem>)

/**
 * Loads every json file in the classpath `scenarios` directory. Decoding is strict: an unknown or misspelt field is a
 * problem, not silently dropped. Local and free: reads files only.
 */
object ScenarioFixtureLoader {
    private const val RESOURCE_DIR = "scenarios"

    private val strictJson = Json { ignoreUnknownKeys = false }

    fun loadAll(): FixtureLoadResult {
        val dir = resourceDirectory()
        val files = Files.list(dir).use { s -> s.filter { it.extension == "json" }.sorted().toList() }
        return load(files)
    }

    fun load(files: List<Path>): FixtureLoadResult {
        val scenarios = mutableListOf<Scenario>()
        val problems = mutableListOf<FixtureProblem>()
        for (file in files) {
            val decoded = runCatching { strictJson.decodeFromString<Scenario>(file.readText()) }
            decoded.onFailure { e ->
                val reason = if (e is SerializationException || e is IllegalArgumentException) e.message else e.toString()
                problems += FixtureProblem(file.name, "does not decode: ${reason?.lineSequence()?.firstOrNull()}")
            }
            decoded.onSuccess { scenario ->
                ScenarioValidator.validate(scenario).forEach { problems += FixtureProblem(file.name, it) }
                if (file.name != "${scenario.id}.json") {
                    problems += FixtureProblem(file.name, "file name must be ${scenario.id}.json")
                }
                scenarios += scenario
            }
        }
        scenarios.groupBy { it.id }.filterValues { it.size > 1 }.keys.forEach {
            problems += FixtureProblem(it, "duplicate scenario id")
        }
        return FixtureLoadResult(scenarios, problems)
    }

    private fun resourceDirectory(): Path {
        val url = checkNotNull(ScenarioFixtureLoader::class.java.classLoader.getResource(RESOURCE_DIR)) {
            "classpath directory '$RESOURCE_DIR' not found"
        }
        check(url.protocol == "file") { "fixtures are read from a directory on the classpath, not '${url.protocol}'" }
        return Paths.get(url.toURI())
    }
}
