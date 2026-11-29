package nl.vintik.examspector.infra.aws.agentorchestrator.contract

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Configuration-contract test (task 10.3, Requirements 8.1, 8.5, 8.6, 8.22): the Gateway runs its policy engine in
 * `ENFORCE`, every tool has a Gateway target and a schema, every protected tool is covered by a policy, and
 * no tool is protected (suggest-only, Feature 2). The resource counts are exact, so a fifth tool or
 * a second Gateway cannot appear unnoticed. Runs on every build; no model, no AWS.
 *
 * The protected set and the tool set are stated here independently of the template and of the production code.
 */
class PolicyEnforcementContractTest {

    private val template: Map<String, Any?> by lazy { SamTemplate.load() }

    @Test
    fun `the real template satisfies the whole policy contract`() {
        assertEquals(emptyList(), violations(template))
    }

    @Test
    fun `gateway policy engine mode is exactly ENFORCE and references the policy engine`() {
        val config = gatewayEngineConfig(template)
        assertEquals("ENFORCE", config["Mode"].toString())
        assertTrue("ToolPolicyEngine" in config["Arn"].toString())
    }

    @Test
    fun `gateway authorizer is AWS_IAM`() {
        assertEquals("AWS_IAM", SamTemplate.properties(template, GATEWAY)["AuthorizerType"].toString())
    }

    @Test
    fun `resource counts are exactly four targets, one gateway, one engine, one harness and one endpoint`() {
        assertEquals(4, count(template, "GatewayTarget"))
        assertEquals(1, count(template, "Gateway"))
        assertEquals(1, count(template, "PolicyEngine"))
        assertEquals(1, count(template, "Harness"))
        assertEquals(1, count(template, "HarnessEndpoint"))
    }

    @Test
    fun `every tool has exactly one gateway target with a matching tool schema`() {
        assertEquals(TOOLS, schemaToolNames(template).sorted())
    }

    @Test
    fun `every tool is named by a permit policy`() {
        TOOLS.forEach { tool ->
            assertTrue(policiesNaming(template, tool).any { it.startsWith("permit") }, "no permit policy names $tool")
        }
    }

    @Test
    fun `each tool has exactly one permit policy and there are no other permits`() {
        TOOLS.forEach { tool ->
            assertEquals(1, policiesNaming(template, tool).count { it.startsWith("permit") }, "permits for $tool")
        }
        assertEquals(4, policyStatements(template).count { it.startsWith("permit") })
    }

    @Test
    fun `the only forbids are the id-format forbids on fetch, review and validate`() {
        val forbids = policyStatements(template).filter { it.startsWith("forbid") }
        assertEquals(3, forbids.size)
        // The tools that take an inspection id (F-006, F-007): each id is shape-constrained.
        val constrained = listOf("fetch_reference_chunk", "review_question", "validate_question_structure")
        constrained.forEach { tool ->
            val forbid = forbids.single { "___$tool\"" in it }
            assertTrue("context.input.inspectionId" in forbid, "inspection id format must be constrained for $tool")
            // An unscoped forbid is analysed against AgentCore::OAuthUser too, for which no permit applies,
            // and is rejected as "Overly Restrictive". Scope it to the IAM principal the permits name.
            assertTrue(
                Regex("""forbid\(\s*principal == AgentCore::IamEntity::""").containsMatchIn(forbid),
                "forbid for $tool must name the IamEntity principal, not an unscoped principal",
            )
        }
        assertTrue("context.input.chunkId" in forbids.single { "___fetch_reference_chunk\"" in it }, "chunk id format must be constrained")
        assertTrue(forbids.none { "___revalidate_corrected_question\"" in it }, "revalidate takes a proposal, not an id")
    }

    @Test
    fun `no cedar policy carries a temporal or guardrails clause and no policy names a removed tool`() {
        val statements = policyStatements(template) + cedarFiles().map { it.readText() }
        assertTrue(statements.isNotEmpty())
        statements.forEach { statement ->
            assertTrue(!FORBIDDEN_CLAUSE.containsMatchIn(statement), "temporal/guardrails clause in: $statement")
            assertTrue("publish_repair_proposal" !in statement && "request_repair_approval" !in statement)
        }
    }

    @Test
    fun `the cedar source files mirror the template policies - four permits and three forbids`() {
        val files = cedarFiles().map { it.readText().trim() }
        assertEquals(7, files.size)
        assertEquals(4, files.count { it.startsWith("permit") })
        assertEquals(3, files.count { it.startsWith("forbid") })
        TOOLS.forEach { tool ->
            assertEquals(1, files.count { it.startsWith("permit") && "___$tool\"" in it }, "permit file for $tool")
        }
    }

    // ── negative controls on doctored templates ─────────────────────────────────────────────────

    @Test
    fun `negative control - a missing or duplicated permit is detected`() {
        assertTrue(violations(doctored(extraPolicy = policy("P_dup", "permit", "review_question")))
            .any { "review_question" in it && "exactly one permit" in it })
        assertTrue(violations(doctored(dropPermitFor = "fetch_reference_chunk"))
            .any { "fetch_reference_chunk" in it && "exactly one permit" in it })
    }

    @Test
    fun `negative control - a temporal or guardrails clause is detected`() {
        listOf("temporal", "guardrails").forEach { word ->
            val extra = policy("P_x", "forbid", "review_question", "when { context.$word.x }")
            assertTrue(violations(doctored(extraPolicy = extra)).any { "temporal or guardrails" in it }, word)
        }
    }

    @Test
    fun `negative control - LOG_ONLY mode is detected`() {
        assertTrue(violations(doctored(mode = "LOG_ONLY")).any { "ENFORCE" in it })
        assertEquals(emptyList(), violations(doctored()), "control: the doctoring itself is sound")
    }

    @Test
    fun `negative control - a fifth gateway target is detected`() {
        assertTrue(violations(doctored(extraTarget = true)).any { "GatewayTarget" in it })
    }

    // ── helpers ──────────────────────────────────────────────────────────────────────────────────

    private companion object {
        const val GATEWAY = "ToolGateway"
        val TOOLS = listOf(
            "fetch_reference_chunk",
            "review_question",
            "revalidate_corrected_question",
            "validate_question_structure",
        ).sorted()
        val FORBIDDEN_CLAUSE = Regex("temporal|guardrails", RegexOption.IGNORE_CASE)

        fun type(name: String) = "AWS::BedrockAgentCore::$name"

        fun count(template: Map<String, Any?>, shortType: String): Int =
            SamTemplate.resources(template).values.count { it["Type"] == type(shortType) }

        @Suppress("UNCHECKED_CAST")
        fun gatewayEngineConfig(template: Map<String, Any?>): Map<String, Any?> =
            SamTemplate.properties(template, GATEWAY)["PolicyEngineConfiguration"] as? Map<String, Any?> ?: emptyMap()

        @Suppress("UNCHECKED_CAST")
        fun schemaToolNames(template: Map<String, Any?>): List<String> =
            SamTemplate.resources(template).values
                .filter { it["Type"] == type("GatewayTarget") }
                .flatMap { res ->
                    val props = res["Properties"] as Map<String, Any?>
                    val mcp = (props["TargetConfiguration"] as Map<String, Any?>)["Mcp"] as Map<String, Any?>
                    val lambda = mcp["Lambda"] as Map<String, Any?>
                    ((lambda["ToolSchema"] as Map<String, Any?>)["InlinePayload"] as List<Map<String, Any?>>)
                        .map { it["Name"].toString() }
                }

        @Suppress("UNCHECKED_CAST")
        fun policyStatements(template: Map<String, Any?>): List<String> =
            SamTemplate.resources(template).values
                .filter { it["Type"] == type("Policy") }
                .map {
                    val definition = (it["Properties"] as Map<String, Any?>)["Definition"] as Map<String, Any?>
                    (definition["Cedar"] as Map<String, Any?>)["Statement"].toString().trim()
                }

        /** Statements whose action is the given tool (Gateway action ids end in `___<tool>`). */
        fun policiesNaming(template: Map<String, Any?>, tool: String): List<String> =
            policyStatements(template).filter { "___$tool\"" in it }

        fun violations(template: Map<String, Any?>): List<String> {
            val problems = mutableListOf<String>()
            val config = gatewayEngineConfig(template)
            if (config["Mode"]?.toString() != "ENFORCE") problems += "Gateway policy engine Mode must be exactly ENFORCE"
            if ("ToolPolicyEngine" !in config["Arn"].toString()) problems += "Gateway does not reference the PolicyEngine"
            if (SamTemplate.properties(template, GATEWAY)["AuthorizerType"]?.toString() != "AWS_IAM") {
                problems += "Gateway authorizer must be AWS_IAM"
            }
            mapOf("GatewayTarget" to 4, "Gateway" to 1, "PolicyEngine" to 1, "Harness" to 1, "HarnessEndpoint" to 1)
                .forEach { (t, n) -> if (count(template, t) != n) problems += "expected $n $t but found ${count(template, t)}" }
            if (schemaToolNames(template).sorted() != TOOLS) problems += "tool schemas do not match the four tools"
            TOOLS.forEach { tool ->
                val permits = policiesNaming(template, tool).count { it.startsWith("permit") }
                if (permits != 1) problems += "tool $tool must have exactly one permit policy but has $permits"
            }
            if (policyStatements(template).any { FORBIDDEN_CLAUSE.containsMatchIn(it) }) {
                problems += "a Cedar policy carries a temporal or guardrails clause"
            }
            return problems
        }

        /** A minimal template carrying just what the contract reads. */
        fun doctored(
            mode: String = "ENFORCE",
            extraTarget: Boolean = false,
            extraPolicy: String = "",
            dropPermitFor: String? = null,
        ): Map<String, Any?> {
            val targets = TOOLS.joinToString("\n") { tool -> target("T_$tool", tool) } +
                if (extraTarget) "\n" + target("T_fifth", "fifth_tool") else ""
            val policies = TOOLS.filter { it != dropPermitFor }.map { tool ->
                policy("P_$tool", "permit", tool)
            }.joinToString("\n") + (if (extraPolicy.isNotEmpty()) "\n" + extraPolicy else "")
            return SamTemplate.parse(
                """
                Resources:
                  ToolPolicyEngine:
                    Type: AWS::BedrockAgentCore::PolicyEngine
                  ToolGateway:
                    Type: AWS::BedrockAgentCore::Gateway
                    Properties:
                      AuthorizerType: AWS_IAM
                      PolicyEngineConfiguration:
                        Arn: !GetAtt ToolPolicyEngine.PolicyEngineArn
                        Mode: $mode
                  ExamSpectorHarness:
                    Type: AWS::BedrockAgentCore::Harness
                  ExamSpectorHarnessEndpoint:
                    Type: AWS::BedrockAgentCore::HarnessEndpoint
                """.trimIndent() + "\n" + targets + "\n" + policies,
            )
        }

        fun target(id: String, tool: String) =
            """
            |  $id:
            |    Type: AWS::BedrockAgentCore::GatewayTarget
            |    Properties:
            |      TargetConfiguration:
            |        Mcp:
            |          Lambda:
            |            ToolSchema:
            |              InlinePayload:
            |              - Name: "$tool"
            """.trimMargin()

        fun policy(id: String, effect: String, tool: String, whenClause: String = "") =
            """
            |  $id:
            |    Type: AWS::BedrockAgentCore::Policy
            |    Properties:
            |      Definition:
            |        Cedar:
            |          Statement: !Sub |
            |            $effect(principal, action == AgentCore::Action::"${tool.replace('_', '-')}___$tool", resource) $whenClause;
            """.trimMargin()

        /** The `.cedar` source files next to the template (kept identical to the embedded statements). */
        fun cedarFiles(): List<java.io.File> =
            requireNotNull(SamTemplate.locate().parentFile.resolve("policies").listFiles { f -> f.extension == "cedar" })
                .sortedBy { it.name }
    }
}
