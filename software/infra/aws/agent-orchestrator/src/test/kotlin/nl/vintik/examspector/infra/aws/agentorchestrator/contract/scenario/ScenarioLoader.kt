package nl.vintik.examspector.infra.aws.agentorchestrator.contract.scenario

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File

/** A Scenario_File that cannot be read as a JSON object. The message always names the file. */
internal class ScenarioFormatException(message: String) : RuntimeException(message)

/**
 * One parsed Scenario_File.
 *
 * [nn] is `null` when the file name does not follow `NN-name.json`; the validator reports that, the loader
 * does not decide it. [json] is the parsed document, exposed so later features can reuse the loader
 * (Requirement 13.4) from this module's test source set.
 */
internal data class ScenarioFile(
    val specFolder: String,
    val fileName: String,
    val nn: Int?,
    val json: JsonObject,
) {
    /** `<specFolder>/<fileName>`, the prefix of every violation message. */
    val label: String get() = "$specFolder/$fileName"
}

/**
 * Reads `scenarios/<Spec_Folder>/NN-name.json` into [ScenarioFile]s. Pure file reading: no network, no AWS.
 * Files are returned in ascending file-name order, which is ascending `NN` for well-formed names.
 */
internal object ScenarioLoader {

    private val FILE_NAME = Regex("^(\\d{2})-[a-z0-9][a-z0-9-]*\\.json$")
    private val parser = Json

    /** The `scenarios/` folder at the repository root, or `null` while no scenario has been authored. */
    fun scenariosRoot(): File? = File(ShellBridge.repositoryRoot(), "scenarios").takeIf { it.isDirectory }

    /** The `.kiro/specs/` folder at the repository root. */
    fun specsRoot(): File = File(ShellBridge.repositoryRoot(), ".kiro/specs")

    /** Every Spec_Folder under [root], each with its parsed files. */
    fun loadAll(root: File): Map<String, List<ScenarioFile>> =
        root.listFiles { entry -> entry.isDirectory }.orEmpty()
            .sortedBy { it.name }
            .associate { it.name to loadFolder(it) }

    /** The `*.json` files directly inside [folder]; the folder name is taken literally as the Spec_Folder. */
    fun loadFolder(folder: File): List<ScenarioFile> =
        folder.listFiles { entry -> entry.isFile && entry.name.endsWith(".json") }.orEmpty()
            .sortedBy { it.name }
            .map { read(it, folder.name) }

    /** Parses one file. Throws [ScenarioFormatException] naming the file when it is not a JSON object. */
    fun read(file: File, specFolder: String): ScenarioFile {
        val label = "$specFolder/${file.name}"
        val element = runCatching { parser.parseToJsonElement(file.readText()) }
            .getOrElse { throw ScenarioFormatException("$label: not valid JSON") }
        val json = element as? JsonObject ?: throw ScenarioFormatException("$label: the document must be a JSON object")
        return ScenarioFile(
            specFolder = specFolder,
            fileName = file.name,
            nn = FILE_NAME.matchEntire(file.name)?.groupValues?.get(1)?.toInt(),
            json = json,
        )
    }

    /** Serialises [file] and parses it again; used by the round-trip check (Requirements 1.8, 9.9). */
    fun reparse(file: ScenarioFile): JsonObject =
        parser.parseToJsonElement(parser.encodeToString(JsonObject.serializer(), file.json)) as JsonObject
}
