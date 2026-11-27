package nl.vintik.examspector.infra.aws.evalaws.inspection

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.eval.scenario.Scenario

/**
 * Maps a fixture [Scenario] to the `POST /v1/inspections` body (docs/api/openapi.yaml, `InspectionRequest`).
 *
 * The fixture and the wire use different vocabularies, so this is a translation, not a copy:
 * - `MULTIPLE_CHOICE` -> `SINGLE_ANSWER`, `MULTIPLE_RESPONSE` -> `MULTIPLE_ANSWER` (the request format enum);
 * - `correctOptionIds` -> one `isCorrect` flag per option;
 * - `examContext.guidelines` -> `examContext.styleGuidelines`.
 *
 * It emits ONLY the fields `InspectionRequest` declares (`stem`, `options`, `format`, `examContext`,
 * `referenceChunks`). The server owns every harness parameter, so model, prompt, tools, limits, temperature,
 * actor id and session ids are never produced, whatever the fixture says. Pure: no AWS, no logging.
 */
internal object InspectionRequestMapper {
    /** The complete set of top-level members this mapper may emit. A test pins it to the OpenAPI schema. */
    val EMITTED_MEMBERS: Set<String> = setOf("stem", "options", "format", "examContext", "referenceChunks")

    fun toJsonObject(scenario: Scenario): JsonObject {
        val question = scenario.question
        val correct = question.correctOptionIds.toSet()
        return buildJsonObject {
            put("stem", question.stem)
            putJsonArray("options") {
                question.options.forEach { option ->
                    add(
                        buildJsonObject {
                            put("id", option.id)
                            put("text", option.text)
                            put("isCorrect", option.id in correct)
                        },
                    )
                }
            }
            put("format", wireFormat(question.format))
            scenario.examContext
                ?.takeIf { it.examName != null || it.objective != null || it.guidelines != null }
                ?.let { context ->
                    put(
                        "examContext",
                        buildJsonObject {
                            context.examName?.let { put("examName", it) }
                            context.objective?.let { put("objective", it) }
                            context.guidelines?.let { put("styleGuidelines", it) }
                        },
                    )
                }
            if (scenario.referenceChunks.isNotEmpty()) {
                put(
                    "referenceChunks",
                    buildJsonArray {
                        scenario.referenceChunks.forEach { chunk ->
                            add(
                                buildJsonObject {
                                    put("chunkId", chunk.chunkId)
                                    put("text", chunk.text)
                                    chunk.source?.let { put("source", it) }
                                },
                            )
                        }
                    },
                )
            }
        }
    }

    fun toJson(scenario: Scenario): String = Json.encodeToString(JsonObject.serializer(), toJsonObject(scenario))

    internal fun wireFormat(format: QuestionFormat): String = when (format) {
        QuestionFormat.MULTIPLE_CHOICE -> "SINGLE_ANSWER"
        QuestionFormat.MULTIPLE_RESPONSE -> "MULTIPLE_ANSWER"
    }
}
