package nl.vintik.examspector.infra.aws.agentorchestrator.contract

import nl.vintik.examspector.infra.aws.agentorchestrator.RepairBudgetConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Configuration-contract test (task 11.6, Requirements 9.7, 15.2, 18.8): the harness carries no environment
 * variables, tool Lambda environments hold only allow-listed non-secret keys, the Runner owns the repair budget,
 * the Runner and harness limits nest, and the Runner is never retried automatically. Zero model cost.
 */
class AgentOrchestratorContractTest {

    private val template: Map<String, Any?> by lazy { SamTemplate.load() }

    @Test
    fun `harness declares no EnvironmentVariables`() {
        assertEquals(emptyList(), harnessEnvViolations(template))
    }

    @Test
    fun `tool Lambda environments hold only allow-listed keys`() {
        TOOLS.forEach { assertTrue(it in SamTemplate.resources(template), "$it missing") }
        assertEquals(emptyList(), toolEnvViolations(template))
    }

    @Test
    fun `runner environment holds only allow-listed keys and carries REPAIR_MAX_ATTEMPTS`() {
        val env = envOf(template, RUNNER)
        assertTrue(RepairBudgetConfig.MAX_ATTEMPTS_ENV in env, "Runner must carry REPAIR_MAX_ATTEMPTS")
        assertEquals(emptyList(), envKeyViolations(RUNNER, env.keys, RUNNER_KEYS))
    }

    @Test
    fun `REPAIR_MAX_ATTEMPTS resolves to a parameter defaulting to 3 and RepairBudgetConfig reads it`() {
        assertEquals("RepairMaxAttempts", envOf(template, RUNNER)[RepairBudgetConfig.MAX_ATTEMPTS_ENV])
        assertEquals("3", parameterDefault(template, "RepairMaxAttempts"))
        val configured = RepairBudgetConfig.fromEnvironment(mapOf(RepairBudgetConfig.MAX_ATTEMPTS_ENV to "3"))
        assertEquals(3, configured.maxAttempts)
    }

    @Test
    fun `runner timeout is above the harness timeout`() {
        assertTrue(lambdaTimeout(template, RUNNER) > parameterDefault(template, "HarnessTimeoutSeconds").toInt())
    }

    @Test
    fun `harness MaxIterations is above the repair budget`() {
        val iterations = parameterDefault(template, "HarnessMaxIterations").toInt()
        val budget = parameterDefault(template, "RepairMaxAttempts").toInt()
        assertTrue(iterations > budget, "MaxIterations $iterations must exceed the repair budget $budget")
    }

    @Test
    fun `runner async retries are disabled`() {
        assertEquals(0, retryAttempts(template))
    }

    // ── negative controls ────────────────────────────────────────────────────────────────────────

    @Test
    fun `negative control - harness environment variables are detected`() {
        val bad = SamTemplate.parse(
            """
            Resources:
              ExamSpectorHarness:
                Type: AWS::BedrockAgentCore::Harness
                Properties:
                  EnvironmentVariables:
                    FOO: bar
            """.trimIndent(),
        )
        assertTrue(harnessEnvViolations(bad).isNotEmpty())
    }

    @Test
    fun `negative control - a secret-like or unknown key is detected`() {
        assertTrue(envKeyViolations("T", setOf("API_SECRET"), setOf("INSPECTIONS_TABLE")).isNotEmpty())
        assertTrue(envKeyViolations("T", setOf("DB_PASSWORD"), setOf("DB_PASSWORD")).isNotEmpty())
        assertEquals(emptyList(), envKeyViolations("T", setOf("INSPECTIONS_TABLE"), setOf("INSPECTIONS_TABLE")))
    }

    // ── helpers ──────────────────────────────────────────────────────────────────────────────────

    private companion object {
        const val RUNNER = "InspectionRunnerFunction"
        val TOOLS = listOf(
            "ReviewQuestionFunction",
            "ValidateQuestionStructureFunction",
            "FetchReferenceChunkFunction",
            "RevalidateCorrectedQuestionFunction",
        )
        val TOOL_KEYS = setOf(
            "BEDROCK_REVIEW_MODEL_ID", "AI_REVIEW_ENABLED", "EXPENSIVE_MODEL_ENABLED", "INSPECTIONS_TABLE",
            "JAVA_TOOL_OPTIONS",
        )
        val RUNNER_KEYS = setOf(
            "INSPECTIONS_TABLE", "INSPECTION_RETENTION_HOURS", "AI_REVIEW_ENABLED", "REPAIR_MAX_ATTEMPTS",
            "GUARDRAIL_ID", "GUARDRAIL_VERSION", "SCREENING_MODE", "JAVA_TOOL_OPTIONS",
            // Required by HarnessConfig.fromEnvironment at init; absence fails the SnapStart init.
            "HARNESS_ARN", "HARNESS_ENDPOINT_NAME", "HARNESS_MAX_ITERATIONS", "HARNESS_MAX_TOKENS",
            "HARNESS_TIMEOUT_SECONDS",
        )
        /** Names containing a secret word that are known counts or identifiers, not credentials. */
        val NOT_SECRETS = setOf("HARNESS_MAX_TOKENS")
        val SECRET_WORDS = listOf("SECRET", "PASSWORD", "TOKEN", "CREDENTIAL", "ACCESS_KEY", "API_KEY")

        @Suppress("UNCHECKED_CAST")
        fun envOf(template: Map<String, Any?>, id: String): Map<String, Any?> {
            val own = ((SamTemplate.properties(template, id)["Environment"] as? Map<String, Any?>)
                ?.get("Variables") as? Map<String, Any?>).orEmpty()
            val globals = (((template["Globals"] as? Map<String, Any?>)?.get("Function") as? Map<String, Any?>)
                ?.get("Environment") as? Map<String, Any?>)?.get("Variables") as? Map<String, Any?>
            return globals.orEmpty() + own
        }

        fun envKeyViolations(owner: String, keys: Set<String>, allowed: Set<String>): List<String> =
            keys.flatMap { key ->
                buildList {
                    if (key !in allowed) add("$owner has non-allow-listed env key $key")
                    if (key !in NOT_SECRETS && SECRET_WORDS.any { it in key.uppercase() }) add("$owner env key $key looks secret-like")
                }
            }

        fun toolEnvViolations(template: Map<String, Any?>): List<String> =
            TOOLS.flatMap { envKeyViolations(it, envOf(template, it).keys, TOOL_KEYS) }

        fun harnessEnvViolations(template: Map<String, Any?>): List<String> {
            val env = SamTemplate.properties(template, "ExamSpectorHarness")["EnvironmentVariables"]
            return if (env == null || (env as? Map<*, *>)?.isEmpty() == true) emptyList()
            else listOf("harness EnvironmentVariables must be empty")
        }

        @Suppress("UNCHECKED_CAST")
        fun parameterDefault(template: Map<String, Any?>, name: String): String =
            ((template["Parameters"] as Map<String, Map<String, Any?>>).getValue(name)["Default"]).toString()

        fun lambdaTimeout(template: Map<String, Any?>, id: String): Int =
            SamTemplate.properties(template, id)["Timeout"].toString().toInt()

        @Suppress("UNCHECKED_CAST")
        fun retryAttempts(template: Map<String, Any?>): Int? =
            ((SamTemplate.properties(template, RUNNER)["EventInvokeConfig"] as? Map<String, Any?>)
                ?.get("MaximumRetryAttempts"))?.toString()?.toIntOrNull()
    }
}
