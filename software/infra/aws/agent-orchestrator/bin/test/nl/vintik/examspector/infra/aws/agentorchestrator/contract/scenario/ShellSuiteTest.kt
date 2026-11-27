package nl.vintik.examspector.infra.aws.agentorchestrator.contract.scenario

import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Runs the shell test suite `scripts/tests/run-tests.sh` as part of the Gradle build (task 1.3,
 * Requirement 9.1). Skipped, with the missing tools named, when bash, jq or python3 is unavailable.
 * No model, no AWS.
 */
class ShellSuiteTest {

    @Test
    fun `shell suite exits zero`() {
        val missing = ShellBridge.missing()
        assumeTrue(missing.isEmpty(), "shell suite skipped, missing tools: ${missing.joinToString()}")

        val result = ShellBridge.run("bash scripts/tests/run-tests.sh")

        assertFalse(result.timedOut, "shell suite timed out")
        assertEquals(0, result.exitCode, "shell suite failed:\n${result.stdout}\n${result.stderr}")
    }
}
