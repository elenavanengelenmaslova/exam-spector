package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures.FETCH_TOOL
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures.REVALIDATE_TOOL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NoCitationOutsideFetchedEvaluatorTest {
    private val evaluator = NoCitationOutsideFetchedEvaluator()
    private fun fetch(id: String?, spanId: String, ok: Boolean = true) = SpanFixtures.toolSpan(
        FETCH_TOOL, spanId, status = if (ok) "success" else "error", statusCode = if (ok) "OK" else "ERROR",
        arguments = id?.let { """{"chunkId":"$it"}""" },
    )
    private fun revalidate(vararg ids: String, spanId: String = "r1", start: Long = 500) = SpanFixtures.toolSpan(
        REVALIDATE_TOOL, spanId, start = start,
        arguments = """{"question":{"stem":"x"},"citations":[${ids.joinToString(",") { """{"chunkId":"$it","supports":"s"}""" }}]}""",
    )

    @Test
    fun `citing only fetched chunks passes`() {
        assertEquals("PASS", runEvaluator(evaluator, null, fetch("c1", "s1"), revalidate("c1")).label())
    }

    @Test
    fun `citing an unfetched chunk fails without echoing the id`() {
        val out = runEvaluator(evaluator, null, fetch("c1", "s1"), revalidate("c1", "invented-9"))
        assertEquals("FAIL", out.label())
        assertTrue("invented-9" !in out.toString())
    }

    @Test
    fun `a failed fetch does not make a chunk retrieved`() {
        assertEquals("FAIL", runEvaluator(evaluator, null, fetch("c1", "s1", ok = false), revalidate("c1")).label())
    }

    @Test
    fun `no citation passes and only the last proposal counts`() {
        assertEquals("PASS", runEvaluator(evaluator, null, revalidate(spanId = "r1")).label())
        assertEquals("PASS", runEvaluator(evaluator, null, revalidate("bad", spanId = "r1", start = 300), revalidate("c1", spanId = "r2", start = 600), fetch("c1", "s1")).label())
    }

    @Test
    fun `reference report citations are checked too`() {
        val ref = """{"report":{"proposal":{"citations":[{"chunkId":"ghost"}]}}}"""
        assertEquals("FAIL", runEvaluator(evaluator, ref, fetch("c1", "s1")).label())
    }

    @Test
    fun `unreadable arguments are NO_ARGUMENTS never a pass`() {
        val noArgsRevalidate = SpanFixtures.toolSpan(REVALIDATE_TOOL, "r1", arguments = null)
        assertEquals("NO_ARGUMENTS", runEvaluator(evaluator, null, noArgsRevalidate).code())
        assertEquals("NO_ARGUMENTS", runEvaluator(evaluator, null, fetch(null, "s1"), revalidate("c1")).code())
    }
}
