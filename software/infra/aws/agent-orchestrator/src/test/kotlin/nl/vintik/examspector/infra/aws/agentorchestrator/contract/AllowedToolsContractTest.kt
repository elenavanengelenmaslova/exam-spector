package nl.vintik.examspector.infra.aws.agentorchestrator.contract

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Configuration-contract test (task 10.1, Requirements 8.2, 8.3, 8.19, 8.20): the harness's `AllowedTools`
 * is exactly the four Gateway tool selectors, holds no Forbidden_Tool_Selector,
 * and the harness declares no tool type beyond the Gateway (no inline function).
 *
 * The expected list is derived here from the tool names and the Gateway tool-server name, not copied from
 * the template, so a drifting template cannot also drift the expectation. Runs on every build; no model, no AWS.
 */
class AllowedToolsContractTest {

    private val harness: Map<String, Any?> by lazy {
        SamTemplate.properties(SamTemplate.load(), "ExamSpectorHarness")
    }

    @Test
    fun `the runner's endpoint tracks the current harness version (F-002)`() {
        // Without TargetVersion the endpoint stays pinned to the version that existed when it was created,
        // so a changed AllowedTools or model config never reaches the runner. That hid every F-002 fix.
        val endpoint = SamTemplate.properties(SamTemplate.load(), "ExamSpectorHarnessEndpoint")
        // SamTemplate renders the !GetAtt short form as "<Resource>.<Attribute>".
        assertEquals("ExamSpectorHarness.Version", endpoint["TargetVersion"]?.toString())
    }

    @Test
    fun `AllowedTools equals exactly the four gateway selectors`() {
        assertEquals(EXPECTED.sorted(), allowedTools(harness).sorted())
        assertEquals(allowedTools(harness).size, allowedTools(harness).toSet().size, "no duplicate selectors")
    }

    @Test
    fun `AllowedTools has exactly four selectors and names no approval or publish tool`() {
        val selectors = allowedTools(harness)
        assertEquals(4, selectors.size)
        assertTrue(selectors.none { "request_repair_approval" in it || "publish_repair_proposal" in it })
    }

    @Test
    fun `there are exactly four gateway targets and each one backs one allowed selector`() {
        @Suppress("UNCHECKED_CAST")
        val targets = SamTemplate.resources(SamTemplate.load()).values
            .filter { it["Type"] == "AWS::BedrockAgentCore::GatewayTarget" }
            .map { it["Properties"] as Map<String, Any?> }
        assertEquals(4, targets.size)
        val fromTargets = targets.flatMap { props ->
            val name = props["Name"].toString()
            @Suppress("UNCHECKED_CAST")
            val mcp = (props["TargetConfiguration"] as Map<String, Any?>)["Mcp"] as Map<String, Any?>
            @Suppress("UNCHECKED_CAST")
            val lambda = mcp["Lambda"] as Map<String, Any?>
            @Suppress("UNCHECKED_CAST")
            val schema = lambda["ToolSchema"] as Map<String, Any?>
            @Suppress("UNCHECKED_CAST")
            (schema["InlinePayload"] as List<Map<String, Any?>>).map { "@$GATEWAY_TOOL_SERVER/${name}___${it["Name"]}" }
        }
        assertEquals(EXPECTED.sorted(), fromTargets.sorted())
    }

    @Test
    fun `every AllowedTools selector fits the 64 character CloudFormation limit`() {
        val tooLong = allowedTools(harness).filter { it.length > MAX_SELECTOR_LENGTH }
        assertEquals(emptyList(), tooLong)
        assertEquals(emptyList(), EXPECTED.filter { it.length > MAX_SELECTOR_LENGTH })
    }

    @Test
    fun `every model-facing tool name is hyphen free`() {
        // F-002: Amazon Nova Pro cannot reliably emit tool names containing a hyphen ("Model produced invalid
        // sequence as part of ToolUse"). The model-facing name is `<target>___<tool>`; the Gateway name in the
        // `@<gateway>/` selector prefix is not part of it, so only the part after the slash is checked.
        val names = allowedTools(harness).map { it.substringAfter('/') }
        assertEquals(EXPECTED.size, names.size)
        val bad = names.filterNot { Regex("^[A-Za-z0-9_]+$").matches(it) }
        assertEquals(emptyList(), bad, "model-facing tool names must match ^[A-Za-z0-9_]+$")
    }

    @Test
    fun `AllowedTools contains no forbidden selector`() {
        assertEquals(emptyList(), forbiddenIn(allowedTools(harness)))
    }

    @Test
    fun `harness declares only the gateway tool group and no inline function`() {
        val tools = (harness["Tools"] as List<*>).map { it as Map<*, *> }
        assertEquals(listOf("agentcore_gateway"), tools.map { it["Type"].toString() })
        assertEquals(GATEWAY_TOOL_SERVER, tools.single { it["Type"] == "agentcore_gateway" }["Name"])
        assertTrue(tools.none { it["Type"] == "inline_function" }, "no inline tool may be declared")
    }

    @Test
    fun `harness declares no skills, remote MCP, browser or code interpreter and memory is disabled`() {
        val keys = harness.keys.map { it.lowercase() }
        UNDECLARED_KEYWORDS.forEach { word ->
            assertTrue(keys.none { it.contains(word) }, "harness must not declare a '$word' property: $keys")
        }
        val memory = harness["Memory"] as Map<*, *>
        assertEquals(setOf("Disabled"), memory.keys, "harness memory must be only Disabled")
    }

    @Test
    fun `negative control - wildcard shell and file_read selectors are detected`() {
        val doctored = EXPECTED + listOf("*", "shell", "file_read")
        assertEquals(listOf("*", "shell", "file_read"), forbiddenIn(doctored))
        assertNotEquals(EXPECTED.sorted(), doctored.sorted(), "an extra selector must break the exact-match assertion")
    }

    @Test
    fun `negative control - every forbidden selector is detected, including file_ pattern matches`() {
        (FORBIDDEN + listOf("file_read", "file_write_all", "@builtin/anything", "@examspector-tools/x___shell")).forEach {
            assertEquals(listOf(it), forbiddenIn(listOf(it)), "'$it' must be flagged")
        }
        assertEquals(emptyList(), forbiddenIn(EXPECTED))
    }

    @Test
    fun `negative control - a doctored template is caught end to end and tolerates intrinsic tags`() {
        val doctored = SamTemplate.parse(
            """
            Resources:
              ExamSpectorHarness:
                Type: AWS::BedrockAgentCore::Harness
                Properties:
                  ExecutionRoleArn: !GetAtt HarnessExecutionRole.Arn
                  AllowedTools:
                    - "*"
                    - shell
                    - file_read
            """.trimIndent(),
        )
        val tools = allowedTools(SamTemplate.properties(doctored, "ExamSpectorHarness"))
        assertEquals(listOf("*", "shell", "file_read"), forbiddenIn(tools))
        assertNotEquals(EXPECTED.sorted(), tools.sorted())
    }

    private companion object {
        const val GATEWAY_TOOL_SERVER = "examspector-tools"

        /**
         * Gateway target name per tool. Explicit, not derived: CloudFormation limits each AllowedTools entry to
         * 64 characters, so the two longest tools use short target names.
         */
        val GATEWAY_TARGETS = mapOf(
            "review_question" to "review",
            "validate_question_structure" to "validate",
            "fetch_reference_chunk" to "fetch",
            "revalidate_corrected_question" to "revalidate",
        )

        /** Gateway selectors are `@<harness tool name>/<gateway target name>___<tool name>`. */
        val EXPECTED: List<String> =
            GATEWAY_TARGETS.map { (tool, target) -> "@$GATEWAY_TOOL_SERVER/${target}___$tool" }

        /** CloudFormation property validation: AWS::BedrockAgentCore::Harness AllowedTools item maxLength. */
        const val MAX_SELECTOR_LENGTH = 64

        /** The Forbidden_Tool_Selectors of the requirements glossary. */
        val FORBIDDEN = listOf(
            "*", "@builtin", "shell", "read", "write", "edit", "file_operations", "file_*",
            "subagent", "web_fetch", "todo_write", "retrieve_context",
        )

        val UNDECLARED_KEYWORDS = listOf("skill", "mcp", "browser", "codeinterpreter", "code_interpreter", "subagent")

        @Suppress("UNCHECKED_CAST")
        fun allowedTools(harness: Map<String, Any?>): List<String> =
            (harness["AllowedTools"] as List<Any?>).map { it.toString() }

        /**
         * Selectors that are, or whose bare tool name is, a Forbidden_Tool_Selector: exact names, anything
         * containing a wildcard, `@builtin` and `file_*` prefixes.
         */
        fun forbiddenIn(selectors: List<String>): List<String> = selectors.filter(::isForbidden)

        fun isForbidden(selector: String): Boolean =
            listOf(selector, selector.substringAfterLast('/'), selector.substringAfterLast("___")).any { name ->
                name in FORBIDDEN || '*' in name || name.startsWith("file_") || name.startsWith("@builtin")
            }
    }
}
