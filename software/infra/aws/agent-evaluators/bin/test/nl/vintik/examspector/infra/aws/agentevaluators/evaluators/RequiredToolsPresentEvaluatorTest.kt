package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures.FETCH_TOOL
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures.REVIEW_TOOL
import kotlin.test.Test
import kotlin.test.assertEquals

class RequiredToolsPresentEvaluatorTest {
    private val evaluator = RequiredToolsPresentEvaluator()
    private val review = SpanFixtures.toolSpan(REVIEW_TOOL, "s1")
    private val fetchFailed = SpanFixtures.toolSpan(FETCH_TOOL, "s2", status = "error", statusCode = "ERROR")
    private val fetchOk = SpanFixtures.toolSpan(FETCH_TOOL, "s3")

    @Test
    fun `passes when every required tool succeeded`() {
        val out = runEvaluator(evaluator, """{"requiredTools":["review_question","fetch_reference_chunk"]}""", review, fetchOk)
        assertEquals("PASS", out.label())
    }

    @Test
    fun `a failed call does not count and the missing tool is named`() {
        val out = runEvaluator(evaluator, """{"requiredTools":["review_question","fetch_reference_chunk"]}""", review, fetchFailed)
        assertEquals("FAIL", out.label())
        assert("FETCH_REFERENCE_CHUNK" in out.toString())
    }

    @Test
    fun `a failure followed by a success passes`() {
        assertEquals("PASS", runEvaluator(evaluator, """{"requiredTools":["fetch_reference_chunk"]}""", fetchFailed, fetchOk).label())
    }

    @Test
    fun `missing or unusable ground truth is an error not a pass`() {
        assertEquals("NO_REQUIRED_TOOLS", runEvaluator(evaluator, """{"verdict":"REPAIRED"}""", review).code())
        assertEquals("UNKNOWN_REQUIRED_TOOL", runEvaluator(evaluator, """{"requiredTools":["shell"]}""", review).code())
    }

    @Test
    fun `an empty requirement list passes`() {
        assertEquals("PASS", runEvaluator(evaluator, """{"requiredTools":[]}""", review).label())
    }
}
