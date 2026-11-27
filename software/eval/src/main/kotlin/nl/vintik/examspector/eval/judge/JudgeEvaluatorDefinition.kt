package nl.vintik.examspector.eval.judge

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * The AgentCore custom LLM-as-a-judge evaluator for a rubric, as data. Local and free: nothing is created in AWS.
 *
 * Property names were checked against the current AWS::BedrockAgentCore::Evaluator reference and the
 * CreateEvaluator developer guide (2026-11-21): `EvaluatorConfig.LlmAsAJudge` takes `Instructions`, `ModelConfig`
 * (`BedrockEvaluatorModelConfig` with required `ModelId` and optional `InferenceConfig`) and `RatingScale`
 * (exactly one of `Categorical`, `Numerical`, `MultiDimensional`; categorical entries are `Label` + `Definition`).
 * The code-based config has no rating scale; this one requires it.
 *
 * The model id is a variable, never a literal in the rubric: it comes from [JudgeModelPolicy].
 */
data class JudgeEvaluatorDefinition(
    val name: String,
    val description: String,
    val level: String,
    val instructions: String,
    val ratingScale: List<JudgeRatingDefinition>,
    val modelId: String,
    val maxTokens: Int,
    val temperature: Double,
    val rubricFingerprint: JudgeRubricFingerprint,
) {
    init {
        require(name.matches(NAME_PATTERN)) { "Evaluator name must match ${NAME_PATTERN.pattern}: $name" }
        require(description.length in 1..200) { "Description must be 1..200 characters" }
        require(level == SESSION) { "The judge reads the whole session (proposal, retrieved chunks, claims), so it is SESSION level" }
        require(instructions.contains(JudgeRubric.CONTEXT_PLACEHOLDER)) { "Instructions need a placeholder valid for $level" }
        require(maxTokens >= 1) { "maxTokens must be >= 1" }
        require(temperature in 0.0..1.0) { "temperature must be within 0..1" }
    }

    /** CreateEvaluator `evaluatorConfig` (camelCase) as used by the CLI and SDKs. */
    fun toApiEvaluatorConfig(): JsonObject = buildJsonObject {
        put("llmAsAJudge", buildJsonObject {
            put("instructions", JsonPrimitive(instructions))
            put("modelConfig", buildJsonObject {
                put("bedrockEvaluatorModelConfig", buildJsonObject {
                    put("modelId", JsonPrimitive(modelId))
                    put("inferenceConfig", buildJsonObject {
                        put("maxTokens", JsonPrimitive(maxTokens))
                        put("temperature", JsonPrimitive(temperature))
                    })
                })
            })
            put("ratingScale", buildJsonObject {
                put("categorical", ratingScaleJson("label", "definition"))
            })
        })
    }

    /** The same configuration as the CloudFormation `EvaluatorConfig` property (PascalCase). */
    fun toCloudFormationEvaluatorConfig(): JsonObject = buildJsonObject {
        put("LlmAsAJudge", buildJsonObject {
            put("Instructions", JsonPrimitive(instructions))
            put("ModelConfig", buildJsonObject {
                put("BedrockEvaluatorModelConfig", buildJsonObject {
                    put("ModelId", JsonPrimitive(modelId))
                    put("InferenceConfig", buildJsonObject {
                        put("MaxTokens", JsonPrimitive(maxTokens))
                        put("Temperature", JsonPrimitive(temperature))
                    })
                })
            })
            put("RatingScale", buildJsonObject {
                put("Categorical", ratingScaleJson("Label", "Definition"))
            })
        })
    }

    private fun ratingScaleJson(labelKey: String, definitionKey: String): JsonElement =
        JsonArray(ratingScale.map { r ->
            buildJsonObject {
                put(labelKey, JsonPrimitive(r.label))
                put(definitionKey, JsonPrimitive(r.definition))
            }
        })

    companion object {
        const val SESSION = "SESSION"
        const val DEFAULT_NAME = "ExamSpector_QuestionRepairJudge"
        private val NAME_PATTERN = Regex("^[a-zA-Z][a-zA-Z0-9_]{0,47}$")

        /** Deterministic judging: a low temperature, and a token budget for the service's reason-then-score output. */
        const val DEFAULT_MAX_TOKENS = 1024
        const val DEFAULT_TEMPERATURE = 0.0

        fun of(
            load: JudgeRubricLoad,
            judgeModelId: String,
            agentModelId: String = JudgeModelPolicy.DEFAULT_AGENT_MODEL_ID,
            name: String = DEFAULT_NAME,
        ): JudgeEvaluatorDefinition = JudgeEvaluatorDefinition(
            name = name,
            description = "ExamSpector LLM judge, ${load.rubric.version}: scores a repair proposal PASS, FAIL or BORDERLINE.",
            level = SESSION,
            instructions = load.rubric.evaluatorInstructions(),
            ratingScale = load.rubric.ratingScale,
            modelId = JudgeModelPolicy.require(judgeModelId, agentModelId),
            maxTokens = DEFAULT_MAX_TOKENS,
            temperature = DEFAULT_TEMPERATURE,
            rubricFingerprint = load.fingerprint,
        )
    }
}
