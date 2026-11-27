package nl.vintik.examspector.infra.aws.agentorchestrator.contract

import nl.vintik.examspector.infra.aws.agentorchestrator.EvalModelOverride
import nl.vintik.examspector.infra.aws.agentorchestrator.InspectionRequest
import nl.vintik.examspector.infra.aws.api.dto.ReviewRequest
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Configuration-contract test (task 9.1, pillar P6): the eval-only model override cannot become a caller
 * choice and cannot widen the IAM boundary. Zero model cost, no AWS.
 */
class EvalModelOverrideContractTest {
    private val template: Map<String, Any?> by lazy { SamTemplate.load() }

    private fun fields(type: Class<*>): Set<String> =
        type.declaredFields.filter { !Modifier.isStatic(it.modifiers) }.map { it.name }.toSet()

    @Test
    fun `public request DTOs declare no model-selecting field`() {
        val forbidden = Regex("(?i)model|override|temperature|systemPrompt|allowedTools|maxTokens")
        listOf(InspectionRequest::class.java, ReviewRequest::class.java).forEach { type ->
            assertEquals(emptySet(), fields(type).filter { forbidden.containsMatchIn(it) }.toSet(), type.name)
        }
    }

    @Test
    fun `the override flag is not set on any function or resource in the template`() {
        val text = SamTemplate.locate().readText()
        assertFalse(text.contains(EvalModelOverride.ENABLED_ENV), "override must be OFF in every deployment")
        assertFalse(text.contains(EvalModelOverride.MODEL_ID_ENV))
    }

    @Test
    fun `override restates the harness model settings so only the model id varies`() {
        @Suppress("UNCHECKED_CAST")
        val model = (SamTemplate.properties(template, "ExamSpectorHarness")["Model"] as Map<String, Any?>)
            .getValue("BedrockModelConfig") as Map<String, Any?>
        assertEquals(EvalModelOverride.API_FORMAT, model["ApiFormat"])
        assertEquals(EvalModelOverride.MAX_TOKENS_PER_CALL, (model["MaxTokens"] as Number).toInt())
        assertEquals(EvalModelOverride.TEMPERATURE.toDouble(), (model["Temperature"] as Number).toDouble(), 1e-6)
    }

    @Test
    fun `override accepts only approved families and no Marketplace model`() {
        assertTrue(EvalModelOverride.isApprovedFamily("eu.amazon.nova-pro-v1:0"))
        assertTrue(EvalModelOverride.isApprovedFamily("openai.gpt-oss-120b-1:0"))
        assertFalse(EvalModelOverride.isApprovedFamily("anthropic.claude-3-haiku-20240307-v1:0"))
        assertFalse(EvalModelOverride.isApprovedFamily("eu.anthropic.claude-sonnet-4-20250514-v1:0"))
        assertFalse(EvalModelOverride.isApprovedFamily("*"))
    }
}
