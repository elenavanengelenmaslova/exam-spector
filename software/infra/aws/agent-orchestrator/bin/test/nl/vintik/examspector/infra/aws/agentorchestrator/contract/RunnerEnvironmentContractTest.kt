package nl.vintik.examspector.infra.aws.agentorchestrator.contract

import nl.vintik.examspector.infra.aws.agentorchestrator.HarnessConfig
import nl.vintik.examspector.infra.aws.agentorchestrator.RepairBudgetConfig
import nl.vintik.examspector.infra.aws.agentorchestrator.ScreeningConfig
import nl.vintik.examspector.infra.aws.agentstore.InspectionStoreConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

/**
 * Configuration-contract test: the environment the SAM template gives the inspection runner must satisfy
 * every fail-fast config reader the handler runs at construction (SnapStart init).
 *
 * Regression: the runner was deployed without HARNESS_ARN and the other HARNESS_* variables, so
 * `HarnessConfig.fromEnvironment` threw during init and the function version never stabilised.
 * Parameter references resolve to their template defaults; other intrinsics resolve to a placeholder.
 * Zero model cost, no AWS.
 */
class RunnerEnvironmentContractTest {

    private val template: Map<String, Any?> by lazy { SamTemplate.load() }

    @Suppress("UNCHECKED_CAST")
    private fun runnerEnvironment(): Map<String, String> {
        val globals = ((template["Globals"] as Map<String, Any?>)["Function"] as Map<String, Any?>)
        val parameters = template["Parameters"] as Map<String, Map<String, Any?>>
        fun variables(holder: Map<String, Any?>): Map<String, Any?> =
            ((holder["Environment"] as? Map<String, Any?>)?.get("Variables") as? Map<String, Any?>).orEmpty()
        val raw = variables(globals) + variables(SamTemplate.properties(template, "InspectionRunnerFunction"))
        return raw.mapValues { (_, value) ->
            val text = value.toString()
            parameters[text]?.get("Default")?.toString() ?: text
        }
    }

    @Test
    fun `runner template environment satisfies every config the runner handler reads at init`() {
        val env = runnerEnvironment()
        val harness = HarnessConfig.fromEnvironment(env)
        assertNotNull(harness.harnessArn)
        assertEquals(null, harness.modelOverride, "eval override must be off in a deployment")
        RepairBudgetConfig.fromEnvironment(env)
        InspectionStoreConfig.fromEnvironment(env)
        ScreeningConfig.fromEnvironment(env)
    }

    @Test
    fun `harness limits on the runner come from the same parameters as the Harness resource`() {
        val env = runnerEnvironment()
        val harness = SamTemplate.properties(template, "ExamSpectorHarness")
        assertEquals(harness["MaxIterations"].toString(), "HarnessMaxIterations")
        assertEquals(20, HarnessConfig.fromEnvironment(env).maxIterations)
        assertEquals(16000, HarnessConfig.fromEnvironment(env).maxTokens)
        assertEquals(240, HarnessConfig.fromEnvironment(env).timeoutSeconds)
    }

    @Test
    fun `negative control - an environment without the harness variables fails fast`() {
        val env = runnerEnvironment().filterKeys { !it.startsWith("HARNESS_") }
        assertFailsWith<IllegalArgumentException> { HarnessConfig.fromEnvironment(env) }
    }
}
