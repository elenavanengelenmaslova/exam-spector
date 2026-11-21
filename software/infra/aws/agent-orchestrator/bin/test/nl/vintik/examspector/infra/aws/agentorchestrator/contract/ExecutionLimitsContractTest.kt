package nl.vintik.examspector.infra.aws.agentorchestrator.contract

import org.yaml.snakeyaml.Yaml
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Configuration-contract test (task 10.2, Requirements 8.4, 8.19): every execution limit and every other
 * behaviour-shaping setting of the harness is declared explicitly, so no Service_Default is in effect, and the
 * timeouts nest correctly (harness < runner Lambda; inspection API within API Gateway's 29 s).
 *
 * Also holds the cheap drift checks: the Gateway tool schemas, the Cedar policies and the system prompt embedded
 * in the template equal their source files, because a SAM template cannot include files. Runs on every build;
 * no model, no AWS.
 */
class ExecutionLimitsContractTest {

    private val template: Map<String, Any?> by lazy { SamTemplate.load() }

    // ── explicit limits ──────────────────────────────────────────────────────────────────────────

    @Test
    fun `harness declares explicit positive MaxIterations MaxTokens and TimeoutSeconds`() {
        assertEquals(emptyList(), limitViolations(template))
    }

    @Test
    fun `harness declares explicit model id, max tokens and temperature`() {
        assertEquals(emptyList(), modelViolations(template))
    }

    @Test
    fun `harness declares an explicit system prompt, truncation config and disabled memory`() {
        assertEquals(emptyList(), behaviourViolations(template))
    }

    // ── timeouts nest ────────────────────────────────────────────────────────────────────────────

    @Test
    fun `harness TimeoutSeconds is below the runner Lambda timeout`() {
        assertEquals(emptyList(), timeoutViolations(template))
        assertTrue(harnessTimeout(template) < lambdaTimeout(template, RUNNER))
    }

    @Test
    fun `inspection API Lambda timeout is at most 29 seconds`() {
        assertTrue(lambdaTimeout(template, API) in 1..29, "API Gateway integration limit is 29 s")
    }

    // ── negative controls on doctored templates ─────────────────────────────────────────────────

    @Test
    fun `negative control - missing MaxIterations is detected`() {
        val violations = limitViolations(doctored(maxIterations = null))
        assertTrue(violations.any { "MaxIterations" in it }, violations.toString())
        assertEquals(emptyList(), limitViolations(doctored()), "control: the doctoring itself is sound")
    }

    @Test
    fun `negative control - non positive limits are detected`() {
        assertTrue(limitViolations(doctored(maxIterations = "0")).any { "MaxIterations" in it })
        assertTrue(limitViolations(doctored(maxTokens = "-1")).any { "MaxTokens" in it })
    }

    @Test
    fun `negative control - missing SystemPrompt is detected`() {
        assertTrue(behaviourViolations(doctored(systemPrompt = false)).any { "SystemPrompt" in it })
        assertEquals(emptyList(), behaviourViolations(doctored()), "control: the doctoring itself is sound")
    }

    @Test
    fun `negative control - harness timeout at or above the runner timeout is detected`() {
        assertTrue(timeoutViolations(doctored(harnessTimeout = "300", runnerTimeout = "300")).isNotEmpty())
        assertTrue(timeoutViolations(doctored(harnessTimeout = "400", runnerTimeout = "300")).isNotEmpty())
        assertEquals(emptyList(), timeoutViolations(doctored(harnessTimeout = "299", runnerTimeout = "300")))
    }

    @Test
    fun `negative control - an API timeout above 29 is detected`() {
        assertTrue(timeoutViolations(doctored(apiTimeout = "30")).any { "29" in it })
    }

    @Test
    fun `parameter defaults are resolved for Ref values`() {
        assertEquals(emptyList(), limitViolations(doctored(maxIterations = "!Ref HarnessMaxIterations")))
        assertEquals(20, resolve(doctored(), "HarnessMaxIterations"))
    }

    // ── drift checks ─────────────────────────────────────────────────────────────────────────────

    @Test
    fun `embedded gateway tool schemas equal tool-schemas json files modulo PascalCase`() {
        val embedded = embeddedToolSchemas(template)
        val files = schemaDir().listFiles { f -> f.extension == "json" }.orEmpty().associate { file ->
            val parsed = file.inputStream().use { Yaml().load<Any?>(it) }
            (parsed as Map<*, *>)["name"].toString() to parsed
        }
        assertTrue(files.isNotEmpty(), "no tool schema files found")
        assertEquals(files.keys, embedded.keys, "every schema file has exactly one embedded GatewayTarget tool")
        files.forEach { (name, expected) -> assertEquals(expected, embedded.getValue(name), "schema drift for $name") }
    }

    @Test
    fun `embedded Cedar policy statements equal policies cedar files`() {
        val embedded = embeddedPolicies(template).map { it.trim() }.sorted()
        val files = File(samDir(), "policies").listFiles { f -> f.extension == "cedar" }.orEmpty()
            .map { it.readText().trim() }.sorted()
        assertTrue(files.isNotEmpty(), "no cedar files found")
        assertEquals(files, embedded)
    }

    @Test
    fun `embedded SystemPrompt equals agent system-prompt md`() {
        val prompt = embeddedSystemPrompt(template)
        assertEquals(File(samDir(), "agent/system-prompt.md").readText().trim(), prompt.trim())
    }

    @Test
    fun `negative control - a drifted Cedar statement is detected`() {
        val real = embeddedPolicies(template).map { it.trim() }.sorted()
        val drifted = (listOf(real.first().replace("principal", "principal /* drift */")) + real.drop(1)).sorted()
        assertNotEquals(real, drifted)
    }

    // ── helpers ──────────────────────────────────────────────────────────────────────────────────

    private companion object {
        const val RUNNER = "InspectionRunnerFunction"
        const val API = "InspectionApiFunction"

        fun samDir(): File = SamTemplate.locate().parentFile
        fun schemaDir(): File = File(samDir(), "tool-schemas")

        fun harness(template: Map<String, Any?>): Map<String, Any?> = SamTemplate.properties(template, "ExamSpectorHarness")

        /** Resolves a `!Ref` to a template parameter (seen as its bare name) to the parameter's Default. */
        fun resolve(template: Map<String, Any?>, value: Any?): Any? {
            @Suppress("UNCHECKED_CAST")
            val params = template["Parameters"] as? Map<String, Map<String, Any?>> ?: return value
            return if (value is String && value in params) params.getValue(value)["Default"] else value
        }

        fun positiveInt(template: Map<String, Any?>, props: Map<String, Any?>, key: String): String? {
            val raw = resolve(template, props[key]) ?: return "$key is not declared explicitly"
            val n = raw.toString().toIntOrNull() ?: return "$key '$raw' is not a number"
            return if (n > 0) null else "$key must be positive but is $n"
        }

        fun limitViolations(template: Map<String, Any?>): List<String> =
            listOf("MaxIterations", "MaxTokens", "TimeoutSeconds").mapNotNull { positiveInt(template, harness(template), it) }

        @Suppress("UNCHECKED_CAST")
        fun modelViolations(template: Map<String, Any?>): List<String> {
            val config = ((harness(template)["Model"] as? Map<String, Any?>)?.get("BedrockModelConfig") as? Map<String, Any?>)
                ?: return listOf("Model.BedrockModelConfig is not declared")
            val problems = mutableListOf<String>()
            // ModelId has no parameter Default by design (decision D4): a !Ref to it is explicit enough.
            if (config["ModelId"]?.toString().isNullOrBlank()) problems += "ModelId is not declared"
            positiveInt(template, config, "MaxTokens")?.let { problems += "BedrockModelConfig $it" }
            if (config["Temperature"] == null) problems += "Temperature is not declared"
            return problems
        }

        @Suppress("UNCHECKED_CAST")
        fun behaviourViolations(template: Map<String, Any?>): List<String> {
            val h = harness(template)
            val problems = mutableListOf<String>()
            val prompt = h["SystemPrompt"] as? List<Map<String, Any?>>
            if (prompt.isNullOrEmpty() || prompt.any { it["Text"]?.toString().isNullOrBlank() }) problems += "SystemPrompt is not declared"
            val truncation = h["Truncation"] as? Map<String, Any?>
            if (truncation == null || truncation["Strategy"] == null || truncation["Config"] == null) {
                problems += "Truncation strategy and config are not declared"
            }
            val memory = h["Memory"] as? Map<String, Any?>
            if (memory == null || memory.keys != setOf("Disabled")) problems += "Memory is not disabled"
            return problems
        }

        fun harnessTimeout(template: Map<String, Any?>): Int =
            resolve(template, harness(template)["TimeoutSeconds"]).toString().toInt()

        fun lambdaTimeout(template: Map<String, Any?>, id: String): Int =
            SamTemplate.properties(template, id)["Timeout"]?.toString()?.toIntOrNull() ?: error("$id has no explicit Timeout")

        fun timeoutViolations(template: Map<String, Any?>): List<String> {
            val problems = mutableListOf<String>()
            val h = harnessTimeout(template)
            val runner = lambdaTimeout(template, RUNNER)
            if (h >= runner) problems += "harness TimeoutSeconds $h must be below the runner Timeout $runner"
            val api = lambdaTimeout(template, API)
            if (api > 29) problems += "inspection API Timeout $api exceeds the 29 s API Gateway limit"
            return problems
        }

        /** Gateway tool schemas embedded in the template, with PascalCase keys lowered to the JSON-file casing. */
        @Suppress("UNCHECKED_CAST")
        fun embeddedToolSchemas(template: Map<String, Any?>): Map<String, Any?> =
            SamTemplate.resources(template).values
                .filter { it["Type"] == "AWS::BedrockAgentCore::GatewayTarget" }
                .flatMap { res ->
                    val props = res["Properties"] as Map<String, Any?>
                    val mcp = (props["TargetConfiguration"] as Map<String, Any?>)["Mcp"] as Map<String, Any?>
                    val lambda = mcp["Lambda"] as Map<String, Any?>
                    ((lambda["ToolSchema"] as Map<String, Any?>)["InlinePayload"] as List<Any?>).map(::decapitalizeKeys)
                }
                .associateBy { (it as Map<*, *>)["name"].toString() }

        fun decapitalizeKeys(value: Any?): Any? = when (value) {
            is Map<*, *> -> value.entries.associate { (k, v) ->
                k.toString().replaceFirstChar { it.lowercase() } to decapitalizeKeys(v)
            }
            is List<*> -> value.map(::decapitalizeKeys)
            else -> value
        }

        @Suppress("UNCHECKED_CAST")
        fun embeddedPolicies(template: Map<String, Any?>): List<String> =
            SamTemplate.resources(template).values
                .filter { it["Type"] == "AWS::BedrockAgentCore::Policy" }
                .map {
                    val definition = (it["Properties"] as Map<String, Any?>)["Definition"] as Map<String, Any?>
                    (definition["Cedar"] as Map<String, Any?>)["Statement"].toString()
                }

        @Suppress("UNCHECKED_CAST")
        fun embeddedSystemPrompt(template: Map<String, Any?>): String =
            (harness(template)["SystemPrompt"] as List<Map<String, Any?>>).joinToString("\n") { it["Text"].toString() }

        /** A minimal template carrying just what the contract reads. A null limit or false prompt omits it. */
        fun doctored(
            maxIterations: String? = "20",
            maxTokens: String = "16000",
            harnessTimeout: String = "240",
            runnerTimeout: String = "300",
            apiTimeout: String = "29",
            systemPrompt: Boolean = true,
        ): Map<String, Any?> {
            val iterations = maxIterations?.let { "MaxIterations: $it" } ?: "# no MaxIterations"
            val prompt = if (systemPrompt) "SystemPrompt: [{Text: You are a test agent.}]" else "# no SystemPrompt"
            return SamTemplate.parse(
                """
                Parameters:
                  HarnessMaxIterations:
                    Type: Number
                    Default: 20
                Resources:
                  ExamSpectorHarness:
                    Type: AWS::BedrockAgentCore::Harness
                    Properties:
                      Model:
                        BedrockModelConfig:
                          ModelId: !Ref AgentModelId
                          MaxTokens: 4096
                          Temperature: 0.1
                      $prompt
                      Truncation:
                        Strategy: summarization
                        Config:
                          Summarization:
                            SummaryRatio: 0.3
                      $iterations
                      MaxTokens: $maxTokens
                      TimeoutSeconds: $harnessTimeout
                      Memory:
                        Disabled: {}
                  InspectionRunnerFunction:
                    Type: AWS::Serverless::Function
                    Properties:
                      Timeout: $runnerTimeout
                  InspectionApiFunction:
                    Type: AWS::Serverless::Function
                    Properties:
                      Timeout: $apiTimeout
                """.trimIndent(),
            )
        }
    }
}
