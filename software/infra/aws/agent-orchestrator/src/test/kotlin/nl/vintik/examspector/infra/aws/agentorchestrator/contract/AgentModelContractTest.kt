package nl.vintik.examspector.infra.aws.agentorchestrator.contract

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Configuration-contract test (task 11.5, Requirements 16.1, 16.2, 16.6): the agent model is the decision record
 * (Amazon Nova Pro through the EU inference profile; availability recorded in architecture.md), and the Harness
 * execution role's Bedrock grant names only that inference profile and its foundation-model ARNs.
 * Zero model cost, no AWS.
 */
class AgentModelContractTest {

    private val template: Map<String, Any?> by lazy { SamTemplate.load() }

    @Suppress("UNCHECKED_CAST")
    private fun bedrockStatement(): Map<String, Any?> {
        val props = SamTemplate.properties(template, "HarnessExecutionRole")
        val policies = props["Policies"] as List<Map<String, Any?>>
        val doc = policies.map { it["PolicyDocument"] as Map<String, Any?> }.first()
        return (doc["Statement"] as List<Map<String, Any?>>).single { it["Sid"] == "InvokeAgentModel" }
    }

    @Test
    fun `AgentModelId defaults to the decision record`() {
        @Suppress("UNCHECKED_CAST")
        val p = (template["Parameters"] as Map<String, Map<String, Any?>>).getValue("AgentModelId")
        assertEquals(DECISION_RECORD_MODEL_ID, p["Default"])
    }

    @Test
    fun `bedrock grant names only the agent inference profile and its foundation-model arns`() {
        val s = bedrockStatement()
        assertEquals(
            setOf("bedrock:InvokeModel", "bedrock:InvokeModelWithResponseStream"),
            (s["Action"] as List<*>).map { it.toString() }.toSet(),
        )
        val resources = s["Resource"] as List<*>
        assertEquals(2, resources.size)
        val profile = resources[0].toString()
        assertTrue(profile.contains(":inference-profile/") && profile.contains("AgentModelId"), profile)
        val foundation = resources[1].toString()
        assertTrue(foundation.contains("foundation-model/") && foundation.contains("AgentModelId"), foundation)
        assertFalse(resources.any { it.toString().trim() == "*" || it.toString().contains("foundation-model/*") })
    }

    @Test
    fun `no marketplace permission and no service-wide bedrock grant in the template`() {
        val flat = template.toString().lowercase()
        assertFalse("aws-marketplace:" in flat, "aws-marketplace:* permissions are forbidden")
        assertFalse("anthropic." in flat, "no Marketplace (Anthropic) model")
        val actions = allActions(template)
        assertFalse(actions.any { it == "*" || it == "bedrock:*" }, "service-wide bedrock grant is forbidden")
    }

    /** Every IAM `Action` value found in the template, lower-cased (ARNs are not actions). */
    private fun allActions(node: Any?): List<String> = when (node) {
        is Map<*, *> -> node.flatMap { (k, v) ->
            if (k == "Action") when (v) {
                is List<*> -> v.map { it.toString().lowercase() }
                null -> emptyList()
                else -> listOf(v.toString().lowercase())
            } else allActions(v)
        }
        is List<*> -> node.flatMap { allActions(it) }
        else -> emptyList()
    }

    private companion object {
        /** The D4 decision record (docs/delivery-plan.md; availability check recorded in architecture.md). */
        const val DECISION_RECORD_MODEL_ID = "eu.amazon.nova-pro-v1:0"
    }
}
