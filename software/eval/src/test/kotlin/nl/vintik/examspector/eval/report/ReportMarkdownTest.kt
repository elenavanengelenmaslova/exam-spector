package nl.vintik.examspector.eval.report

import nl.vintik.examspector.eval.report.ReportTestData.CANARY
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Local, zero model cost. */
class ReportMarkdownTest {
    private val full = ReportMarkdown.render(ReportBuilder.build(ReportTestData.input()))
    private val bare = ReportMarkdown.render(ReportBuilder.build(ReportTestData.input(withOptional = false)))

    @Test
    fun `output is deterministic`() {
        assertEquals(full, ReportMarkdown.render(ReportBuilder.build(ReportTestData.input())))
        assertEquals(full, ReportMarkdown.render(ReportBuilder.build(ReportTestData.input(outcomes = ReportTestData.input().outcomes.reversed()))))
    }

    @Test
    fun `not calibrated banner comes first`() {
        assertTrue(full.startsWith("> **NOT CALIBRATED**"))
        assertTrue(bare.startsWith("> **NOT CALIBRATED**"))
    }

    @Test
    fun `headline always shows incomplete and not evaluated counts`() {
        assertTrue(full.contains("| INCOMPLETE | 1 |"))
        assertTrue(full.contains("| NOT_EVALUATED | 1 |"))
        val onlyPass = ReportMarkdown.render(ReportBuilder.build(ReportTestData.input(outcomes = listOf(ReportTestData.passing))))
        assertTrue(onlyPass.contains("| INCOMPLETE | 0 |"))
        assertTrue(onlyPass.contains("| NOT_EVALUATED | 0 |"))
    }

    @Test
    fun `summary has one row per pillar and policy is a separate section`() {
        (1..6).forEach { assertTrue(full.contains("| P$it | "), "missing P$it") }
        val summary = full.substringAfter("## Summary by pillar").substringBefore("## Policy compliance")
        assertFalse(summary.contains("Policy"))
        assertTrue(full.contains("## Policy compliance (reported separately from the pillars)"))
        assertTrue(full.contains("| Status | VIOLATED |"))
    }

    @Test
    fun `unavailable figures render as unavailable with a reason, never zero or blank`() {
        assertEquals("unavailable (no cost recorded)", ReportMarkdown.figure(ReportFigure.unavailable("no cost recorded")))
        assertTrue(bare.contains("unavailable (no cost recorded)"))
        assertTrue(bare.contains("unavailable (no latency measured)"))
        assertTrue(bare.contains("unavailable (no judge calibration was run)"))
    }

    @Test
    fun `measured and estimated figures carry their label`() {
        assertEquals("0.9 (measured)", ReportMarkdown.figure(ReportFigure.measured(0.9)))
        assertEquals("0.015 (estimated)", ReportMarkdown.figure(ReportFigure.estimated(0.015)))
        assertEquals("4 (measured)", ReportMarkdown.figure(ReportFigure.measured(4)))
        assertTrue(full.contains("0.012 (estimated)"))
        assertTrue(full.contains("| Total | 6 |"))
    }

    @Test
    fun `cost table keeps agent judge and total on separate rows`() {
        val cost = full.substringAfter("## Cost").substringBefore("## Latency")
        listOf("| Agent |", "| Judge |", "| Total |").forEach { assertTrue(cost.contains(it)) }
    }

    @Test
    fun `coverage gaps and model comparison are rendered, comparison is optional`() {
        assertTrue(full.contains("## Assertion coverage gaps"))
        val gaps = full.substringAfter("## Assertion coverage gaps").substringBefore("## Cost")
        assertFalse(gaps.contains("No assertion coverage gaps."))
        assertTrue(gaps.contains("| NO_CANARY_IN_RESPONSE |"), "the unevaluated assertion type must be listed")
        assertTrue(gaps.contains("| STORE_STATE_UNCHANGED |"), "the unevaluated assertion type must be listed")
        assertTrue(gaps.contains("ADV-004"), "the scenario carrying the gap must be listed")
        assertTrue(full.contains("## Model comparison (P6)"))
        assertTrue(full.contains("eu.amazon.nova-pro-v1:0"))
        assertFalse(bare.contains("## Model comparison"))
    }

    @Test
    fun `table cells escape pipes and newlines`() {
        val f = ReportFigure.unavailable("a|b\nc")
        val cell = ReportMarkdown.figure(f)
        assertEquals("unavailable (a\\|b c)", cell)
        assertFalse(cell.contains("\n"))
        // Escaping happens at render time only: the model keeps the reason as given.
        assertEquals("a|b\nc", f.reason)
    }

    @Test
    fun `contains no submitted content`() {
        assertFalse(full.contains(CANARY))
        assertFalse(bare.contains(CANARY))
    }
}
