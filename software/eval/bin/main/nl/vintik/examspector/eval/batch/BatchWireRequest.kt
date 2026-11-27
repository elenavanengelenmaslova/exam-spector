package nl.vintik.examspector.eval.batch

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Builds the `StartBatchEvaluation` request body exactly as documented (POST /evaluations/batch-evaluate).
 * A real adapter translates this document into its SDK request; keeping it as plain JSON makes the
 * mapping testable without any AWS dependency.
 *
 * The job is scoped to the caller's own sessions through `dataSourceConfig.cloudWatchLogs.filterConfig.sessionIds`,
 * so a whole-suite or comparison run never scores unrelated sessions in the same log group.
 */
object BatchWireRequest {
    fun toJson(spec: BatchJobSpec): JsonObject = buildJsonObject {
        put("batchEvaluationName", spec.name)
        put("clientToken", spec.clientToken)
        spec.description?.let { put("description", it) }
        putJsonObject("dataSourceConfig") {
            putJsonObject("cloudWatchLogs") {
                putJsonArray("serviceNames") { add(JsonPrimitive(spec.dataSource.serviceName)) }
                if (spec.dataSource.logGroupNames.isNotEmpty()) {
                    putJsonArray("logGroupNames") { spec.dataSource.logGroupNames.forEach { add(JsonPrimitive(it)) } }
                } else {
                    putJsonArray("logGroupNamePrefixes") { spec.dataSource.logGroupNamePrefixes.forEach { add(JsonPrimitive(it)) } }
                }
                putJsonObject("filterConfig") {
                    putJsonArray("sessionIds") { spec.sessions.forEach { add(JsonPrimitive(it.sessionId)) } }
                }
            }
        }
        putJsonArray("evaluators") {
            spec.evaluatorIds.forEach { id -> add(buildJsonObject { put("evaluatorId", id) }) }
        }
        putJsonObject("evaluationMetadata") {
            put("sessionMetadata", JsonArray(spec.sessions.map(::sessionMetadata)))
        }
    }

    private fun sessionMetadata(truth: BatchGroundTruth): JsonObject = buildJsonObject {
        put("sessionId", truth.sessionId)
        put("testScenarioId", truth.testScenarioId)
        if (truth.metadata.isNotEmpty()) {
            putJsonObject("metadata") { truth.metadata.forEach { (key, value) -> put(key, value) } }
        }
        if (truth.hasGroundTruth) {
            putJsonObject("groundTruth") {
                putJsonObject("inline") {
                    if (truth.turns.isNotEmpty()) {
                        putJsonArray("turns") {
                            truth.turns.forEach { turn ->
                                add(
                                    buildJsonObject {
                                        putJsonObject("input") { put("prompt", turn.prompt) }
                                        putJsonObject("expectedResponse") { put("text", turn.expectedResponse) }
                                    },
                                )
                            }
                        }
                    }
                    if (truth.assertions.isNotEmpty()) {
                        putJsonArray("assertions") { truth.assertions.forEach { add(buildJsonObject { put("text", it) }) } }
                    }
                    if (truth.expectedTrajectory.isNotEmpty()) {
                        putJsonObject("expectedTrajectory") {
                            putJsonArray("toolNames") { truth.expectedTrajectory.forEach { add(JsonPrimitive(it)) } }
                        }
                    }
                }
            }
        }
    }
}
