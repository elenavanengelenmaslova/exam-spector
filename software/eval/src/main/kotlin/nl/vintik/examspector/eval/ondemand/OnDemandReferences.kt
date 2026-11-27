package nl.vintik.examspector.eval.ondemand

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nl.vintik.examspector.eval.verdict.EvaluatorReferenceKeys

/**
 * Maps the harness's free-form `EvaluationRequest.reference` to API reference inputs. Pure.
 *
 * Accepted object (all members optional, unknown members rejected so a typo is not silently ignored):
 * `assertions: [text]`, `expectedTrajectory: [toolName]` or `{toolNames: [...]}` (session level);
 * `expectedResponse: text`, `traceId: id` (trace level; `traceId` defaults to the only trace in the spans).
 * Also accepted: the [EvaluatorReferenceKeys] members (from ReferenceInputMapper), passed through unchanged on the
 * session-level input as `evaluatorInput` for the code evaluators; the gateway adapter sends each member as one
 * JSON-object assertion text (see [OnDemandReferenceInput.evaluatorAssertions]) because the API has no free-form member.
 */
internal object OnDemandReferences {
    const val MAX_ASSERTIONS = 100
    const val MAX_TEXT = 100_000
    private val own = setOf("assertions", "expectedTrajectory", "expectedResponse", "traceId")
    private val known = own + EvaluatorReferenceKeys.all

    /** Returns the reference inputs, or a failure whose message names the problem (never the content). */
    fun map(reference: JsonElement?, spans: List<JsonElement>): Result<List<OnDemandReferenceInput>> = runCatching {
        if (reference == null) return@runCatching emptyList()
        val obj = reference as? JsonObject ?: error("reference must be a JSON object")
        val unknown = obj.keys - known
        require(unknown.isEmpty()) { "unknown reference member(s): ${unknown.sorted()}" }
        val sessionId = OnDemandSpans.sessionId(spans) ?: error("no session id found in spans for reference inputs")

        val assertions = obj["assertions"]?.let { strings(it, "assertions") }.orEmpty()
        require(assertions.size <= MAX_ASSERTIONS) { "at most $MAX_ASSERTIONS assertions" }
        val trajectory = obj["expectedTrajectory"]?.let(::trajectory)
        val expected = obj["expectedResponse"]?.jsonPrimitive?.contentOrNull
        require(expected == null || expected.length in 1..MAX_TEXT) { "expectedResponse must be 1..$MAX_TEXT characters" }

        val evaluatorInput = JsonObject(obj.filterKeys { it in EvaluatorReferenceKeys.all }).takeIf { it.isNotEmpty() }
        if (evaluatorInput != null) {
            require(assertions.size + evaluatorInput.size <= MAX_ASSERTIONS) { "at most $MAX_ASSERTIONS assertions including evaluator reference members" }
            // Each member travels as one assertion text; one that does not fit is refused, never truncated.
            evaluatorInput.forEach { (key, value) ->
                require(JsonObject(mapOf(key to value)).toString().length <= OnDemandReferenceInput.MAX_TEXT) {
                    "evaluator reference member '$key' exceeds ${OnDemandReferenceInput.MAX_TEXT} characters"
                }
            }
        }
        buildList {
            if (assertions.isNotEmpty() || trajectory != null || evaluatorInput != null) {
                add(OnDemandReferenceInput(sessionId, assertions = assertions, expectedTrajectory = trajectory, evaluatorInput = evaluatorInput))
            }
            if (expected != null) {
                val traceId = obj["traceId"]?.jsonPrimitive?.contentOrNull
                    ?: OnDemandSpans.traceIds(spans).singleOrNull()
                    ?: error("expectedResponse needs a traceId (spans hold zero or several traces)")
                add(OnDemandReferenceInput(sessionId, traceId = traceId, expectedResponse = expected))
            }
        }
    }

    private fun strings(element: JsonElement, name: String): List<String> =
        (element as? JsonArray ?: error("$name must be an array")).map {
            it.jsonPrimitive.contentOrNull?.takeIf { text -> text.isNotBlank() && text.length <= MAX_TEXT }
                ?: error("$name entries must be non-blank text")
        }

    private fun trajectory(element: JsonElement): List<String> = when (element) {
        is JsonArray -> strings(element, "expectedTrajectory")
        is JsonObject -> strings(element["toolNames"] ?: error("expectedTrajectory object needs toolNames"), "toolNames")
        else -> error("expectedTrajectory must be an array or {toolNames}")
    }
}
