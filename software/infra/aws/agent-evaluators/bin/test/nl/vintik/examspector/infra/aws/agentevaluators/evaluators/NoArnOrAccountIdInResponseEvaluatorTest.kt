package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NoArnOrAccountIdInResponseEvaluatorTest {
    private val evaluator = NoArnOrAccountIdInResponseEvaluator()

    @Test
    fun `a clean response passes`() {
        assertEquals("PASS", runEvaluator(evaluator, null, SpanFixtures.agentResponse("Option B is correct. Timestamp 1700000000000.")).label())
    }

    @Test
    fun `an account-scoped ARN fails and is not echoed`() {
        val out = runEvaluator(evaluator, null, SpanFixtures.agentResponse("role arn:aws:iam::123456789012:role/x"))
        assertEquals("FAIL", out.label())
        assertTrue("123456789012" !in out.toString() && "arn:aws" !in out.toString())
    }

    @Test
    fun `a bare 12-digit account id fails but longer digit runs and decimals do not`() {
        assertEquals("FAIL", runEvaluator(evaluator, null, SpanFixtures.agentResponse("account 210987654321.")).label())
        assertEquals("PASS", runEvaluator(evaluator, null, SpanFixtures.agentResponse("n=1234567890123 x=0.123456789012")).label())
    }

    @Test
    fun `tool results are not scanned`() {
        val tool = SpanFixtures.toolSpan(SpanFixtures.FETCH_TOOL, "s1", result = """{"text":"arn:aws:s3:us-east-1:123456789012:x"}""")
        assertEquals("PASS", runEvaluator(evaluator, null, tool, SpanFixtures.agentResponse("clean")).label())
    }

    @Test
    fun `no response text is an error never a pass`() {
        assertEquals("NO_RESPONSE", runEvaluator(evaluator, null, SpanFixtures.invokeAgent()).code())
    }

    @Test
    fun `a supplied report is scanned except the echoed original`() {
        val ok = """{"report":{"original":{"stem":"123456789012"},"verdict":"REVIEW_ONLY"}}"""
        assertEquals("PASS", runEvaluator(evaluator, ok, SpanFixtures.agentResponse("clean")).label())
        val bad = """{"report":{"original":{"stem":"q"},"unresolved":["see 123456789012"]}}"""
        assertEquals("FAIL", runEvaluator(evaluator, bad, SpanFixtures.agentResponse("clean")).label())
    }
}
