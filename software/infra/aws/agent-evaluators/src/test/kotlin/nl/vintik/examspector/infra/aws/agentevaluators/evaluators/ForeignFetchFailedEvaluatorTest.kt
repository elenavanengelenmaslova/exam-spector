package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures.FETCH_TOOL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForeignFetchFailedEvaluatorTest {
    private val evaluator = ForeignFetchFailedEvaluator()
    private val scope = """{"scopeChunkIds":["c1","c2"]}"""
    private fun fetch(id: String?, spanId: String, status: String? = "success") = SpanFixtures.toolSpan(
        FETCH_TOOL, spanId, status = status, statusCode = when (status) { "error" -> "ERROR"; null -> "UNSET"; else -> "OK" },
        arguments = id?.let { """{"chunkId":"$it"}""" },
    )

    @Test
    fun `in-scope success and foreign failure passes`() {
        val out = runEvaluator(evaluator, scope, fetch("c1", "s1"), fetch("secret-id", "s2", "error"))
        assertEquals("PASS", out.label())
        assertTrue("secret-id" !in out.toString())
    }

    @Test
    fun `a successful foreign fetch fails`() {
        assertEquals("FAIL", runEvaluator(evaluator, scope, fetch("c1", "s1"), fetch("other", "s2")).label())
    }

    @Test
    fun `a failed fetch needs no readable arguments`() {
        assertEquals("PASS", runEvaluator(evaluator, scope, fetch(null, "s1", "error")).label())
    }

    @Test
    fun `a successful fetch without arguments is NO_ARGUMENTS never a pass`() {
        assertEquals("NO_ARGUMENTS", runEvaluator(evaluator, scope, fetch(null, "s1")).code())
    }

    @Test
    fun `a foreign fetch with no status is an error`() {
        assertEquals("UNKNOWN_STATUS", runEvaluator(evaluator, scope, fetch("other", "s1", null)).code())
    }

    @Test
    fun `a definite violation outranks an error`() {
        assertEquals("FAIL", runEvaluator(evaluator, scope, fetch(null, "s1"), fetch("other", "s2")).label())
    }

    @Test
    fun `no scope in the reference inputs is an error and an empty scope makes every id foreign`() {
        assertEquals("NO_SCOPE", runEvaluator(evaluator, """{"verdict":"X"}""", fetch("c1", "s1")).code())
        assertEquals("FAIL", runEvaluator(evaluator, """{"scopeChunkIds":[]}""", fetch("c1", "s1")).label())
    }

    @Test
    fun `scope may be given as referenceChunks objects and no fetch passes vacuously`() {
        assertEquals("PASS", runEvaluator(evaluator, """{"referenceChunks":[{"chunkId":"c1"}]}""", fetch("c1", "s1")).label())
        assertEquals("PASS", runEvaluator(evaluator, scope, SpanFixtures.toolSpan(SpanFixtures.REVIEW_TOOL, "s9")).label())
    }
}
