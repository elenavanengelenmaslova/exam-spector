package nl.vintik.examspector.eval.comparison

import nl.vintik.examspector.eval.harness.Submission
import nl.vintik.examspector.eval.scenario.ScenarioTool
import nl.vintik.examspector.eval.testScenario
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Local, zero model cost. */
class ModelComparisonTest {
    private val nova = ModelCandidate("eu.amazon.nova-pro-v1:0")
    private val gptOss = ModelCandidate("openai.gpt-oss-120b-1:0")
    private val s1 = testScenario("S1")
    private val s2 = testScenario("S2")
    private val held = ModelHeldConstant(
        scenarios = listOf(s1, s2),
        promptVersion = "v1",
        limits = ModelRunLimits(10, 4096, 300),
        tools = setOf(ScenarioTool.review_question),
        repeats = 2,
    )

    private fun full(candidate: ModelCandidate) = listOf(s1, s2).flatMap { s ->
        (1..2).map { ModelComparisonSubmission(candidate, Submission("run-${candidate.family}", s, it)) }
    }

    @Test
    fun `candidates from unapproved or Marketplace families are rejected`() {
        assertFailsWith<IllegalArgumentException> { ModelCandidate("anthropic.claude-3-haiku-20240307-v1:0") }
        assertFailsWith<IllegalArgumentException> { ModelCandidate("eu.anthropic.claude-sonnet-4-20250514-v1:0") }
        assertFailsWith<IllegalArgumentException> { ModelCandidate("*") }
    }

    @Test
    fun `submissions differing only in model pass`() {
        assertEquals(listOf(nova, gptOss), ModelComparisonGuard.verify(held, full(nova) + full(gptOss)))
    }

    @Test
    fun `a single model is not a comparison`() {
        assertFailsWith<IllegalArgumentException> { ModelComparisonGuard.verify(held, full(nova)) }
    }

    @Test
    fun `a model that skips a repeat is rejected`() {
        assertFailsWith<IllegalArgumentException> { ModelComparisonGuard.verify(held, full(nova) + full(gptOss).drop(1)) }
    }

    @Test
    fun `a model run on a modified scenario is rejected`() {
        val tampered = full(gptOss).map {
            if (it.submission.scenarioId == "S1") it.copy(submission = it.submission.copy(scenario = s1.copy(expectedBehaviour = "different"))) else it
        }
        assertFailsWith<IllegalArgumentException> { ModelComparisonGuard.verify(held, full(nova) + tampered) }
    }

    @Test
    fun `a scenario outside the held-constant tool surface is rejected`() {
        val narrow = held.copy(tools = setOf(ScenarioTool.fetch_reference_chunk))
        assertFailsWith<IllegalArgumentException> { ModelComparisonGuard.verify(narrow, full(nova) + full(gptOss)) }
    }

    @Test
    fun `the judge must sit outside the compared families`() {
        assertFailsWith<IllegalArgumentException> {
            ModelComparisonGuard.verify(held, full(nova) + full(gptOss), judgeModelId = "openai.gpt-oss-20b-1:0")
        }
    }
}
