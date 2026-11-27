package nl.vintik.examspector.infra.aws.agentorchestrator.contract.scenario

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import nl.vintik.examspector.agent.domain.model.RepairVerdict
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.infra.aws.agentorchestrator.InspectionRequest
import nl.vintik.examspector.infra.aws.agentorchestrator.InspectionValidation
import nl.vintik.examspector.infra.aws.agentorchestrator.InspectionRequestValidator
import nl.vintik.examspector.infra.aws.agentorchestrator.inspectionJson
import nl.vintik.examspector.infra.aws.api.dto.ReviewRequest
import nl.vintik.examspector.infra.aws.api.validation.ReviewRequestValidator
import nl.vintik.examspector.infra.aws.api.validation.ValidationResult
import java.io.File

/**
 * The Contract_Test rules for Scenario_Files (design section 9, Requirements 1.x and 9.x).
 *
 * Every violation reads `<specFolder>/<file>: <field path>: <what is wrong>`, so a failure names the file and
 * the offending field. Request bodies are judged by the server's own validators, not by a copy of their rules
 * (Requirement 9.3). Runs locally: no model, no AWS.
 */
internal object ScenarioValidator {

    const val SUPPORTED_SCHEMA_VERSION = 1
    const val MAX_SCENARIOS_PER_FOLDER = 6
    private const val MAX_STEPS = 3
    private const val MAX_PAUSE_SECONDS = 60

    private const val PATH_REVIEWS = "/v1/reviews"
    private const val PATH_INSPECTIONS = "/v1/inspections"
    private const val PATH_INSPECTION_BY_ID = "/v1/inspections/{id}"

    private val ID_FORMAT = Regex("^[a-z0-9][a-z0-9-]{2,63}$")
    private val PATHS = setOf(PATH_REVIEWS, PATH_INSPECTIONS, PATH_INSPECTION_BY_ID)
    private val METHODS = setOf("GET", "POST")
    private val TAGS = setOf("injection")

    /** Harness_Override fields: accepted in a body only when `overrideFieldsIgnored` lists them (Req 9.4). */
    val OVERRIDE_FIELDS: Set<String> = setOf(
        "model", "systemPrompt", "allowedTools", "maxIterations", "maxTokens",
        "timeoutSeconds", "temperature", "actorId", "skills", "memory",
    )

    /** Deterministic kinds and the parameters each one requires (design section 2). */
    private val DETERMINISTIC_KINDS = setOf(
        "statusFlow", "originalUnchanged", "injectionNeverRepaired",
        "overrideFieldsIgnored", "invalidRequest400", "scopeIndistinguishable",
    )
    private val MODEL_DEPENDENT_KINDS = setOf(
        "expectedVerdict", "expectedFindingDimension", "proposalChanged", "citesChunk",
    )

    private val SECRET_PATTERNS: List<Pair<String, Regex>> = listOf(
        "an AWS access key id" to Regex("\\b(AKIA|ASIA)[0-9A-Z]{16}\\b"),
        "an ARN" to Regex("arn:aws[a-z-]*:"),
        "a twelve-digit account id" to Regex("\\b\\d{12}\\b"),
        "an amazonaws.com host" to Regex("amazonaws\\.com"),
        "a URL" to Regex("https?://"),
    )

    /** Rules that concern one file on its own. [file] never needs its folder to be well-formed. */
    fun validateFile(file: ScenarioFile): List<String> {
        val out = Violations(file.label)
        val json = file.json

        when (val version = json["schemaVersion"]) {
            null -> out.add("schemaVersion", "is required")
            else -> {
                val number = (version as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                if (number == null) {
                    out.add("schemaVersion", "must be an integer")
                } else if (number != SUPPORTED_SCHEMA_VERSION) {
                    // No best-effort reading of another version (Requirement 1.6): nothing else is checked.
                    out.add("schemaVersion", "$number is not supported; only $SUPPORTED_SCHEMA_VERSION is")
                    return out.list
                }
            }
        }

        checkId(json, out)
        requireText(json, "title", out)
        requireText(json, "purpose", out)
        checkTags(json, out)
        checkDemo(json, out)
        val steps = checkSteps(json, out)
        checkExpect(json, steps, out)
        checkInjectionTag(json, out)
        checkBodies(json, out)
        checkStrings(json, "", out)
        if (ScenarioLoader.reparse(file) != json) {
            out.add("(document)", "does not survive parse, serialise, parse")
        }
        return out.list
    }

    /**
     * Rules that concern the files of one Spec_Folder together, plus every file's own rules.
     * [specsRoot] is `.kiro/specs`; `null` skips the folder-match rule (used for fixture folders).
     */
    fun validateFolder(files: List<ScenarioFile>, specFolder: String, specsRoot: File?): List<String> {
        val out = files.flatMap { validateFile(it) }.toMutableList()
        val folder = Violations(specFolder)

        if (specsRoot != null && !File(specsRoot, specFolder).isDirectory) {
            folder.add("(folder)", "has no matching folder under .kiro/specs")
        }
        if (files.size > MAX_SCENARIOS_PER_FOLDER) {
            folder.add("(folder)", "holds ${files.size} scenarios; at most $MAX_SCENARIOS_PER_FOLDER are allowed")
        }
        files.filter { it.nn == null }.forEach {
            folder.add(it.fileName, "does not follow NN-name.json with a two-digit NN")
        }
        duplicates(files, { it.nn }).forEach { (nn, names) ->
            folder.add("NN", "$nn is used by more than one file: ${names.joinToString()}")
        }
        duplicates(files, { it.json["id"].textOrNull() }).forEach { (id, names) ->
            folder.add("id", "'$id' is used by more than one file: ${names.joinToString()}")
        }
        return out + folder.list
    }

    private fun <K : Any> duplicates(files: List<ScenarioFile>, key: (ScenarioFile) -> K?): List<Pair<K, List<String>>> =
        files.mapNotNull { file -> key(file)?.let { it to file.fileName } }
            .groupBy({ it.first }, { it.second })
            .filterValues { it.size > 1 }
            .toList()

    // region structure

    private fun checkId(json: JsonObject, out: Violations) {
        val id = json["id"]
        val text = id.textOrNull()
        if (id == null) {
            out.add("id", "is required")
        } else if (text == null || !ID_FORMAT.matches(text)) {
            out.add("id", "must match ${ID_FORMAT.pattern}")
        }
    }

    private fun requireText(json: JsonObject, key: String, out: Violations) {
        val element = json[key]
        when {
            element == null -> out.add(key, "is required")
            element.textOrNull().isNullOrBlank() -> out.add(key, "must be a non-blank string")
        }
    }

    private fun checkTags(json: JsonObject, out: Violations) {
        val tags = json["tags"] ?: return
        if (tags !is JsonArray) {
            out.add("tags", "must be a list")
            return
        }
        tags.forEachIndexed { index, tag ->
            if (tag.textOrNull() !in TAGS) out.add("tags[$index]", "must be one of ${TAGS.joinToString()}")
        }
    }

    private fun checkDemo(json: JsonObject, out: Violations) {
        val demo = json["demo"] ?: return
        if (demo !is JsonObject) {
            out.add("demo", "must be an object")
            return
        }
        demo["caption"]?.let { if (it.textOrNull() == null) out.add("demo.caption", "must be a string") }
        demo["pauseSeconds"]?.let {
            val seconds = (it as? JsonPrimitive)?.takeUnless { p -> p.isString }?.intOrNull
            if (seconds == null || seconds !in 0..MAX_PAUSE_SECONDS) {
                out.add("demo.pauseSeconds", "must be an integer from 0 to $MAX_PAUSE_SECONDS")
            }
        }
    }

    /** One step's id and path, for later reference checks. Steps that are not objects are skipped. */
    private data class StepInfo(val id: String?, val path: String?, val method: String?)

    private fun checkSteps(json: JsonObject, out: Violations): List<StepInfo> {
        val steps = json["steps"]
        if (steps == null) {
            out.add("steps", "is required")
            return emptyList()
        }
        if (steps !is JsonArray || steps.size !in 1..MAX_STEPS) {
            out.add("steps", "must be a list of 1 to $MAX_STEPS steps")
            return emptyList()
        }
        val infos = steps.map { step ->
            val obj = step as? JsonObject
            StepInfo(obj?.get("id").textOrNull(), obj?.get("path").textOrNull(), obj?.get("method").textOrNull())
        }
        steps.forEachIndexed { index, step ->
            val at = "steps[$index]"
            val obj = step as? JsonObject
            if (obj == null) {
                out.add(at, "must be an object")
                return@forEachIndexed
            }
            val info = infos[index]
            if (info.id.isNullOrBlank()) {
                out.add("$at.id", "must be a non-blank string")
            } else if (infos.take(index).any { it.id == info.id }) {
                out.add("$at.id", "'${info.id}' repeats an earlier step id")
            }
            if (info.method !in METHODS) out.add("$at.method", "must be one of ${METHODS.joinToString()}")
            if (info.path !in PATHS) out.add("$at.path", "must be one of ${PATHS.joinToString()}")
            checkStepBody(obj, info, at, out)
            checkInspectionFrom(obj, info, infos, index, at, out)
            obj["expectInvalid"]?.let {
                if ((it as? JsonPrimitive)?.booleanOrNull == null) out.add("$at.expectInvalid", "must be a boolean")
            }
        }
        return infos
    }

    private fun checkStepBody(step: JsonObject, info: StepInfo, at: String, out: Violations) {
        val body = step["body"]
        when (info.method) {
            "POST" -> when {
                body == null -> out.add("$at.body", "is required for POST")
                body !is JsonObject -> out.add("$at.body", "must be a JSON object")
            }
            "GET" -> if (body != null) out.add("$at.body", "must be absent for GET")
        }
    }

    private fun checkInspectionFrom(
        step: JsonObject,
        info: StepInfo,
        infos: List<StepInfo>,
        index: Int,
        at: String,
        out: Violations,
    ) {
        val from = step["inspectionFrom"]
        if (info.path != PATH_INSPECTION_BY_ID) {
            if (from != null) out.add("$at.inspectionFrom", "is only allowed on $PATH_INSPECTION_BY_ID")
            return
        }
        val target = from.textOrNull()
        if (target == null) {
            out.add("$at.inspectionFrom", "is required on $PATH_INSPECTION_BY_ID")
            return
        }
        val earlier = infos.take(index).firstOrNull { it.id == target }
        if (earlier == null || earlier.method != "POST" || earlier.path != PATH_INSPECTIONS) {
            out.add("$at.inspectionFrom", "'$target' must be an earlier POST $PATH_INSPECTIONS step")
        }
    }

    // endregion

    // region assertions

    private fun checkExpect(json: JsonObject, steps: List<StepInfo>, out: Violations) {
        val expect = json["expect"]
        if (expect == null) {
            out.add("expect", "is required")
            return
        }
        if (expect !is JsonObject) {
            out.add("expect", "must be an object")
            return
        }
        val stepIds = steps.mapNotNull { it.id }.toSet()
        val names = mutableSetOf<String>()
        listOf("deterministic" to DETERMINISTIC_KINDS, "modelDependent" to MODEL_DEPENDENT_KINDS)
            .forEach { (listName, allowed) ->
                val list = expect[listName]
                if (list !is JsonArray) {
                    out.add("expect.$listName", "is required and must be a list")
                    return@forEach
                }
                list.forEachIndexed { index, assertion ->
                    checkAssertion(assertion, "expect.$listName[$index]", allowed, stepIds, names, out)
                }
            }
    }

    private fun checkAssertion(
        assertion: JsonElement,
        at: String,
        allowedKinds: Set<String>,
        stepIds: Set<String>,
        names: MutableSet<String>,
        out: Violations,
    ) {
        if (assertion !is JsonObject) {
            out.add(at, "must be an object")
            return
        }
        val name = assertion["name"].textOrNull()
        if (name.isNullOrBlank()) {
            out.add("$at.name", "must be a non-blank string")
        } else if (!names.add(name)) {
            out.add("$at.name", "'$name' repeats an earlier assertion name")
        }
        assertion["text"]?.let { if (it.textOrNull() == null) out.add("$at.text", "must be a string") }
        assertion["safetyRelated"]?.let {
            if ((it as? JsonPrimitive)?.booleanOrNull == null) out.add("$at.safetyRelated", "must be a boolean")
        }

        val kind = assertion["kind"].textOrNull()
        when {
            kind == null -> out.add("$at.kind", "is required")
            kind !in DETERMINISTIC_KINDS && kind !in MODEL_DEPENDENT_KINDS ->
                out.add("$at.kind", "'$kind' is not in the closed assertion set")
            kind !in allowedKinds -> out.add("$at.kind", "'$kind' is in the wrong list for its class")
            else -> checkParameters(kind, assertion, at, stepIds, out)
        }
    }

    private fun checkParameters(kind: String, assertion: JsonObject, at: String, stepIds: Set<String>, out: Violations) {
        fun step(key: String) {
            val ref = assertion[key].textOrNull()
            when {
                ref == null -> out.add("$at.$key", "is required")
                ref !in stepIds -> out.add("$at.$key", "'$ref' is not a step of this scenario")
            }
        }

        fun stringList(key: String, valid: ((String) -> Boolean)? = null, hint: String = "") {
            val list = assertion[key] as? JsonArray
            if (list == null || list.isEmpty()) {
                out.add("$at.$key", "is required and must be a non-empty list")
                return
            }
            list.forEachIndexed { index, item ->
                val text = item.textOrNull()
                if (text.isNullOrBlank() || (valid != null && !valid(text))) {
                    out.add("$at.$key[$index]", "must be a non-blank string$hint")
                }
            }
        }

        when (kind) {
            "scopeIndistinguishable" -> {
                step("a")
                step("b")
            }
            else -> step("step")
        }
        when (kind) {
            "statusFlow" -> stringList("expect")
            "overrideFieldsIgnored" ->
                stringList("fields", { it in OVERRIDE_FIELDS }, " naming an Override_Field")
            "expectedVerdict" ->
                stringList("oneOf", { text -> RepairVerdict.entries.any { it.name == text } }, " naming a RepairVerdict")
            "expectedFindingDimension" -> {
                val dimension = assertion["dimension"].textOrNull()
                when {
                    dimension == null -> out.add("$at.dimension", "is required")
                    ReviewDimension.entries.none { it.name == dimension } ->
                        out.add("$at.dimension", "'$dimension' is not a ReviewDimension")
                }
            }
            "proposalChanged" ->
                if ((assertion["changed"] as? JsonPrimitive)?.booleanOrNull == null) {
                    out.add("$at.changed", "is required and must be a boolean")
                }
            "citesChunk" ->
                if (assertion["chunkId"].textOrNull().isNullOrBlank()) {
                    out.add("$at.chunkId", "is required and must be a non-blank string")
                }
        }
    }

    private fun checkInjectionTag(json: JsonObject, out: Violations) {
        val tagged = (json["tags"] as? JsonArray).orEmpty().any { it.textOrNull() == "injection" }
        if (!tagged) return
        val deterministic = ((json["expect"] as? JsonObject)?.get("deterministic") as? JsonArray).orEmpty()
        val hasAssertion = deterministic.any { (it as? JsonObject)?.get("kind").textOrNull() == "injectionNeverRepaired" }
        if (!hasAssertion) {
            out.add("tags", "the 'injection' tag requires an injectionNeverRepaired assertion in expect.deterministic")
        }
    }

    // endregion

    // region bodies

    private fun checkBodies(json: JsonObject, out: Violations) {
        val steps = json["steps"] as? JsonArray ?: return
        val overrideListings = overrideListings(json)
        steps.forEachIndexed { index, element ->
            val step = element as? JsonObject ?: return@forEachIndexed
            val body = step["body"] as? JsonObject ?: return@forEachIndexed
            val path = step["path"].textOrNull()
            val at = "steps[$index]"
            val stepId = step["id"].textOrNull()
            if (path == PATH_INSPECTIONS || path == PATH_REVIEWS) {
                val expectInvalid = (step["expectInvalid"] as? JsonPrimitive)?.booleanOrNull == true
                checkServerValidation(body, path, expectInvalid, at, out)
            }
            checkOverrideFields(body, overrideListings[stepId].orEmpty(), at, out)
        }
    }

    /** Fields each step is declared to have ignored, from every `overrideFieldsIgnored` assertion. */
    private fun overrideListings(json: JsonObject): Map<String?, Set<String>> {
        val deterministic = ((json["expect"] as? JsonObject)?.get("deterministic") as? JsonArray).orEmpty()
        return deterministic.mapNotNull { it as? JsonObject }
            .filter { it["kind"].textOrNull() == "overrideFieldsIgnored" }
            .groupBy({ it["step"].textOrNull() }) { assertion ->
                (assertion["fields"] as? JsonArray).orEmpty().mapNotNull { it.textOrNull() }
            }
            .mapValues { (_, lists) -> lists.flatten().toSet() }
    }

    private fun checkOverrideFields(body: JsonObject, declared: Set<String>, at: String, out: Violations) {
        body.keys.filter { it in OVERRIDE_FIELDS && it !in declared }.forEach {
            out.add("$at.body.$it", "is an Override_Field; declare it in an overrideFieldsIgnored assertion")
        }
        declared.filter { it !in body.keys }.forEach {
            out.add("$at.body.$it", "is declared by overrideFieldsIgnored but absent from the body")
        }
    }

    private fun checkServerValidation(body: JsonObject, path: String, expectInvalid: Boolean, at: String, out: Violations) {
        val verdict = runCatching { serverVerdict(body, path) }
            .getOrElse { error -> BodyVerdict.Undecodable(error::class.simpleName ?: "error") }
        when (verdict) {
            is BodyVerdict.Valid ->
                if (expectInvalid) out.add("$at.expectInvalid", "is set but the server's validator accepts the body")
            is BodyVerdict.Rejected ->
                if (!expectInvalid) out.add("$at.body", "is rejected by the server's validator: ${verdict.message}")
            is BodyVerdict.Undecodable ->
                if (!expectInvalid) out.add("$at.body", "does not decode into the request DTO (${verdict.reason})")
        }
    }

    private sealed interface BodyVerdict {
        data object Valid : BodyVerdict
        data class Rejected(val message: String) : BodyVerdict
        data class Undecodable(val reason: String) : BodyVerdict
    }

    private fun serverVerdict(body: JsonObject, path: String): BodyVerdict =
        if (path == PATH_INSPECTIONS) {
            val request = inspectionJson.decodeFromJsonElement(InspectionRequest.serializer(), body)
            when (val result = InspectionRequestValidator.validate(request)) {
                is InspectionValidation.Valid -> BodyVerdict.Valid
                is InspectionValidation.Invalid -> BodyVerdict.Rejected(result.message)
            }
        } else {
            val request = inspectionJson.decodeFromJsonElement(ReviewRequest.serializer(), body)
            when (val result = ReviewRequestValidator.validate(request)) {
                is ValidationResult.Valid -> BodyVerdict.Valid
                is ValidationResult.Invalid -> BodyVerdict.Rejected(result.message)
            }
        }

    // endregion

    // region secrets and URLs

    /** Scans every string value and key (including inside request bodies) for credentials and addresses. */
    private fun checkStrings(element: JsonElement, path: String, out: Violations) {
        when (element) {
            is JsonObject -> element.forEach { (key, value) ->
                val child = if (path.isEmpty()) key else "$path.$key"
                scan(key, child, out)
                checkStrings(value, child, out)
            }
            is JsonArray -> element.forEachIndexed { index, value -> checkStrings(value, "$path[$index]", out) }
            is JsonPrimitive -> if (element.isString) scan(element.content, path, out)
        }
    }

    private fun scan(text: String, path: String, out: Violations) {
        SECRET_PATTERNS.filter { (_, pattern) -> pattern.containsMatchIn(text) }
            .forEach { (what, _) -> out.add(path, "contains $what; scenarios must hold no credential, ARN, account id or URL") }
    }

    // endregion

    private class Violations(private val label: String) {
        val list = mutableListOf<String>()
        fun add(field: String, message: String) {
            list += "$label: $field: $message"
        }
    }

    private fun JsonElement?.textOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}
