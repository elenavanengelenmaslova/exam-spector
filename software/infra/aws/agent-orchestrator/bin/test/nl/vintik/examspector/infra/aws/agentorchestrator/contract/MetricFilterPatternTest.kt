package nl.vintik.examspector.infra.aws.agentorchestrator.contract

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Checks that the metric filter patterns in `template.yaml` select the real runner log lines they are meant to
 * count (spec 07, F-01), using lines captured from the deployed stack in task 2
 * (`store-fail-sample.txt`, `store-complete-sample.txt`, copied next to this class as test resources).
 *
 * [matches] models only the quoted single-term form we use: a pattern `"term"` matches when the message contains
 * that exact substring, case-sensitively. It is not a CloudWatch filter-syntax engine (no `?` alternatives, no JSON
 * or space-delimited patterns, no `-term` exclusion). Task 4.1 verifies the same patterns against the real
 * `aws logs test-metric-filter`; this test is the free, offline guard that runs on every build.
 *
 * The `store=fail` line format is also pinned to its producer: the literal token must still exist in
 * `DynamoRepairStore.kt`, so renaming the log line breaks this test instead of silently disabling the alarm.
 */
class MetricFilterPatternTest {

    private val template: Map<String, Any?> by lazy { SamTemplate.load() }

    private val failLine: String by lazy { sample("store-fail-sample.txt") }

    private val completeLine: String by lazy { sample("store-complete-sample.txt") }

    private fun sample(name: String): String {
        val stream = checkNotNull(javaClass.getResourceAsStream(name)) { "test resource $name is missing" }
        return stream.use { it.bufferedReader().readText() }.trim()
    }

    private fun filterPattern(id: String): String {
        val resource = SamTemplate.resources(template)[id]
        assertNotNull(resource, "F-01: resource $id (AWS::Logs::MetricFilter) is absent from deployment/aws/sam/template.yaml")
        val pattern = SamTemplate.properties(template, id)["FilterPattern"]
        assertNotNull(pattern, "F-01: $id has no FilterPattern")
        return pattern.toString()
    }

    /** True when [pattern], a single quoted term, is a substring of [message]. */
    private fun matches(pattern: String, message: String): Boolean {
        val trimmed = pattern.trim()
        require(trimmed.length >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            "only the quoted single-term pattern form is modelled, got: $trimmed"
        }
        return message.contains(trimmed.substring(1, trimmed.length - 1))
    }

    @Test
    fun `the failure pattern matches the real store=fail line and not the store=complete line`() {
        val pattern = filterPattern("FailedInspectionsMetricFilter")
        assertTrue(matches(pattern, failLine), "FailedInspectionsMetricFilter pattern $pattern must match the real store=fail line")
        assertFalse(matches(pattern, completeLine), "FailedInspectionsMetricFilter pattern $pattern must not match the real store=complete line")
    }

    @Test
    fun `the complete pattern matches the real store=complete line and not the store=fail line`() {
        val pattern = filterPattern("CompletedInspectionsMetricFilter")
        assertTrue(matches(pattern, completeLine), "CompletedInspectionsMetricFilter pattern $pattern must match the real store=complete line")
        assertFalse(matches(pattern, failLine), "CompletedInspectionsMetricFilter pattern $pattern must not match the real store=fail line")
    }

    @Test
    fun `the feature-unavailable pattern matches neither store line`() {
        val pattern = filterPattern("FeatureUnavailableMetricFilter")
        assertFalse(matches(pattern, failLine), "FeatureUnavailableMetricFilter pattern $pattern must not match the store=fail line")
        assertFalse(matches(pattern, completeLine), "FeatureUnavailableMetricFilter pattern $pattern must not match the store=complete line")
    }

    @Test
    fun `the matcher is a case-sensitive substring match`() {
        assertTrue(matches("\"store=fail\"", "x store=fail y"))
        assertFalse(matches("\"store=fail\"", "x STORE=FAIL y"))
    }

    @Test
    fun `DynamoRepairStore still logs the store=fail token the filter counts`() {
        val source = locateRepositoryRoot().resolve(STORE_SOURCE)
        assertTrue(source.isFile, "producer source not found: $STORE_SOURCE")
        assertTrue("store=fail" in source.readText(), "$STORE_SOURCE no longer contains the literal 'store=fail'; the F-01 metric filter would count nothing")
        assertTrue("store=fail" in failLine, "the captured sample must itself be a store=fail line")
    }

    private fun locateRepositoryRoot(): File = SamTemplate.locate().absoluteFile.parentFile.parentFile.parentFile.parentFile

    private companion object {
        const val STORE_SOURCE =
            "software/infra/aws/agent-store/src/main/kotlin/nl/vintik/examspector/infra/aws/agentstore/DynamoRepairStore.kt"
    }
}
