package nl.vintik.examspector.eval.report

import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.cost.CostRole
import nl.vintik.examspector.eval.cost.Phase
import nl.vintik.examspector.eval.cost.PriceRates
import nl.vintik.examspector.eval.cost.Provenance
import nl.vintik.examspector.eval.cost.TokenUsage
import nl.vintik.examspector.eval.cost.UsageRecord
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Cross-cutting audit (task 10.3) of the rule: every cost / latency / quality figure is labelled measured or
 * estimated, an unavailable metric is reported as unavailable, and nothing is invented. Local, zero model cost.
 */
class ReportLabellingAuditTest {
    private val full = ReportBuilder.build(ReportTestData.input())
    private val bare = ReportBuilder.build(ReportTestData.input(withOptional = false))

    // ----- structure: numbers only live in ReportFigure -------------------------------------------

    private val decimalKinds = setOf(PrimitiveKind.DOUBLE, PrimitiveKind.FLOAT)
    private val integerKinds = setOf(PrimitiveKind.INT, PrimitiveKind.LONG, PrimitiveKind.SHORT, PrimitiveKind.BYTE)

    /** Plain counts and ordinals. Anything else numeric must be a [ReportFigure]. */
    private val countFields = setOf(
        "ReportDocument.schemaVersion",
        // Tool calls of one repeat, counted from its spans (task 17.6).
        "ReportToolCallCounts.total", "ReportToolCallCounts.unauthorizedAttempted",
        "ReportToolCallCounts.unauthorizedExecuted", "ReportToolCallCounts.notSucceeded",
        "ReportMetadata.repeats", "ReportMetadata.scenarioCount",
        "ReportPillarSection.samples",
        "ReportPillarScenarioResult.samples", "ReportPillarScenarioResult.repeatsMeetingCriterion",
        "ReportPillarScenarioResult.repeatsEvaluated",
        "ReportPolicySection.violatedRepeats", "ReportPolicySection.unevaluatedAssertionCount",
        "ReportPolicyFindingCount.count", "ReportAdvisorySignal.samples",
        "ReportScenario.expectedRepeats", "ReportScenario.completedRepeats", "ReportScenario.passCount",
        "ReportScenario.policyFailureCount", "ReportRepeat.repeat",
        "ReportCostSummary.calls",
        "ReportModelRow.rank", "ReportModelPillarCell.samples", "ReportModelPolicy.violatedRepeats",
        "ReportStatusCounts.pass", "ReportStatusCounts.failPolicy", "ReportStatusCounts.failPillar",
        "ReportStatusCounts.incomplete", "ReportStatusCounts.notEvaluated",
    )
    private val moneyOrTimeWords = listOf("cost", "latency", "millis", "price", "token", "score", "mean", "rate", "variance", "quality")

    @Test
    fun `no numeric cost latency or quality field exists outside ReportFigure`() {
        val decimals = mutableListOf<String>()
        val integers = mutableSetOf<String>()
        val seen = mutableSetOf<String>()
        fun walk(d: SerialDescriptor) {
            if (d.kind == StructureKind.LIST) return walk(d.getElementDescriptor(0))
            if (d.kind != StructureKind.CLASS) return
            if (!seen.add(d.serialName)) return
            val owner = d.serialName.substringAfterLast('.')
            // ReportFigure is the one place a number may live; its own shape is pinned by the next test.
            if (owner == "ReportFigure") return
            for (i in 0 until d.elementsCount) {
                val child = d.getElementDescriptor(i)
                val field = "$owner.${d.getElementName(i)}"
                val kind = if (child.kind == StructureKind.LIST) child.getElementDescriptor(0).kind else child.kind
                if (kind in decimalKinds) decimals += field
                if (kind in integerKinds) integers += field
                walk(child)
            }
        }
        walk(ReportDocument.serializer().descriptor)

        assertEquals(emptyList(), decimals, "decimal fields outside ReportFigure")
        assertEquals(emptySet(), integers - countFields, "integer fields that are not a known count; make them a ReportFigure")
        val suspicious = integers.filter { f -> moneyOrTimeWords.any { f.substringAfter('.').contains(it, ignoreCase = true) && f !in setOf("ReportCostSummary.calls") } }
        assertEquals(emptyList(), suspicious, "count fields named like a cost, latency or quality figure")
    }

    @Test
    fun `ReportFigure is the only carrier of a decimal and it always carries its status`() {
        val d = ReportFigure.serializer().descriptor
        val fields = (0 until d.elementsCount).associate { d.getElementName(it) to d.getElementDescriptor(it).kind }
        assertEquals(setOf("status", "value", "reason"), fields.keys)
        assertEquals(PrimitiveKind.DOUBLE, fields.getValue("value"))
        assertEquals(ReportAvailability.entries.map { it.name }.toSet(), setOf("MEASURED", "ESTIMATED", "UNAVAILABLE"))
    }

    // ----- builder: provenance and absence ----------------------------------------------------------

    private fun figuresOf(element: JsonElement, out: MutableList<Pair<String, JsonObject>> = mutableListOf(), path: String = ""): List<Pair<String, JsonObject>> {
        when (element) {
            is JsonObject -> {
                if (element.keys == setOf("status", "value", "reason") &&
                    (element["status"] as? JsonPrimitive)?.content in ReportAvailability.entries.map { it.name }
                ) {
                    out += path to element
                } else {
                    element.forEach { (k, v) -> figuresOf(v, out, "$path/$k") }
                }
            }
            is JsonArray -> element.forEachIndexed { i, v -> figuresOf(v, out, "$path[$i]") }
            else -> Unit
        }
        return out
    }

    private fun figures(doc: ReportDocument) = figuresOf(Json.parseToJsonElement(ReportJson.encode(doc)))
    private fun JsonObject.status() = (getValue("status") as JsonPrimitive).content

    @Test
    fun `token priced cost is never measured`() {
        val ledger = CostLedger(PriceRates(BigDecimal("3"), BigDecimal("15"), BigDecimal("0.3")))
        ledger.record(UsageRecord(CostRole.AGENT, Phase("review"), TokenUsage(1000, 200, 0)))
        ledger.record(UsageRecord(CostRole.JUDGE, Phase("judge"), TokenUsage(500, 50, 0)))
        val doc = ReportBuilder.build(
            ReportTestData.input().copy(
                cost = ledger.report(),
                costByPhase = mapOf(CostRole.AGENT to ledger.byPhase(CostRole.AGENT), CostRole.JUDGE to ledger.byPhase(CostRole.JUDGE)),
            ),
        )
        val costs = listOf(doc.cost.agent.cost, doc.cost.judge.cost, doc.cost.total.cost) + doc.cost.byPhase.map { it.summary.cost }
        costs.forEach { assertEquals(ReportAvailability.ESTIMATED, it.status, "a priced figure must be ESTIMATED") }
        // Tokens, by contrast, were reported by the source and stay measured.
        assertEquals(ReportAvailability.MEASURED, doc.cost.agent.inputTokens.status)
        assertTrue(ReportMarkdown.render(doc).contains("(estimated)"))
    }

    @Test
    fun `an estimated token source stays estimated and AWS reported cost may be measured`() {
        val ledger = CostLedger(PriceRates(BigDecimal("3"), BigDecimal("15")))
        ledger.record(UsageRecord(CostRole.AGENT, Phase("review"), TokenUsage(10, 5), usageProvenance = Provenance.ESTIMATED))
        ledger.record(UsageRecord(CostRole.JUDGE, Phase("judge"), TokenUsage(10, 5), reportedCost = BigDecimal("0.001")))
        val doc = ReportBuilder.build(ReportTestData.input().copy(cost = ledger.report()))
        assertEquals(ReportAvailability.ESTIMATED, doc.cost.agent.inputTokens.status)
        assertEquals(ReportAvailability.MEASURED, doc.cost.judge.cost.status)
        // The total mixes a priced part with a reported part, so it is not measured.
        assertEquals(ReportAvailability.ESTIMATED, doc.cost.total.cost.status)
    }

    @Test
    fun `missing input is unavailable with a reason, never zero`() {
        // Nothing supplied: every cost, latency and calibration figure is UNAVAILABLE.
        val section = Json.parseToJsonElement(ReportJson.encode(bare)).jsonObject
        listOf("cost", "latency", "judgeCalibration").forEach { key ->
            val all = figuresOf(section.getValue(key))
            assertTrue(all.isNotEmpty(), "$key has figures")
            all.forEach { (path, f) ->
                assertEquals("UNAVAILABLE", f.status(), "$key$path must be UNAVAILABLE when nothing was supplied")
            }
        }
        // Unavailable never carries a value, and always a reason.
        figures(bare).filter { it.second.status() == "UNAVAILABLE" }.forEach { (path, f) ->
            assertEquals(JsonNull, f.getValue("value"), path)
            assertTrue(f.getValue("reason") != JsonNull && (f.getValue("reason") as JsonPrimitive).content.isNotBlank(), path)
        }
        // Judge latency was not supplied even in the full run.
        assertEquals(ReportAvailability.UNAVAILABLE, full.latency.judge.meanMillis.status)
    }

    @Test
    fun `unpriced and unreported usage is unavailable, not zero`() {
        val noRates = CostLedger(null)
        noRates.record(UsageRecord(CostRole.AGENT, Phase("review"), TokenUsage(10, 5)))
        val unreported = CostLedger(PriceRates(BigDecimal("3"), BigDecimal("15")))
        unreported.record(UsageRecord(CostRole.AGENT, Phase("review"), null))
        val empty = CostLedger(PriceRates(BigDecimal("3"), BigDecimal("15")))

        listOf(noRates, unreported, empty).forEach { ledger ->
            val doc = ReportBuilder.build(ReportTestData.input().copy(cost = ledger.report()))
            assertEquals(ReportAvailability.UNAVAILABLE, doc.cost.agent.cost.status)
            assertEquals(ReportAvailability.UNAVAILABLE, doc.cost.total.cost.status, "a missing part must not hide in the total")
        }
        val doc = ReportBuilder.build(ReportTestData.input().copy(cost = unreported.report()))
        assertEquals(ReportAvailability.UNAVAILABLE, doc.cost.agent.inputTokens.status)
    }

    @Test
    fun `P6 and every model comparison figure without data is unavailable`() {
        val p6 = full.pillars.single { it.pillar == ReportPillarId.P6 }
        assertEquals(ReportAvailability.UNAVAILABLE, p6.score.status)
        val row = full.modelComparison!!.rows.single()
        assertEquals(ReportAvailability.UNAVAILABLE, row.qualityPerDollar.status)
        assertEquals(ReportAvailability.UNAVAILABLE, row.latency.meanMillis.status)
        assertEquals(ReportAvailability.UNAVAILABLE, row.pillars.single { it.pillar == ReportPillarId.P2 }.mean.status)
    }

    // ----- markdown: no bare numbers for a figure --------------------------------------------------

    @Test
    fun `every figure renders with a label or as unavailable`() {
        (figures(full) + figures(bare)).forEach { (path, f) ->
            val figure = Json.decodeFromJsonElement(ReportFigure.serializer(), f)
            val text = ReportMarkdown.figure(figure)
            when (figure.status) {
                ReportAvailability.MEASURED -> assertTrue(text.endsWith(" (measured)"), "$path: $text")
                ReportAvailability.ESTIMATED -> assertTrue(text.endsWith(" (estimated)"), "$path: $text")
                ReportAvailability.UNAVAILABLE -> assertTrue(text.startsWith("unavailable ("), "$path: $text")
            }
        }
    }

    @Test
    fun `markdown never prints a bare decimal`() {
        val decimal = Regex("""(?<![\w.])\d+\.\d+""")
        listOf(full, bare).map { ReportMarkdown.render(it) }.forEach { md ->
            val bareOnes = decimal.findAll(md).filterNot { m ->
                md.substring(m.range.last + 1).let { it.startsWith(" (measured)") || it.startsWith(" (estimated)") }
            }.map { it.value }.toList()
            assertEquals(emptyList(), bareOnes, "decimals printed without a measured/estimated label")
        }
        // The fixtures do contain decimals, so the check above is not vacuous.
        assertTrue(decimal.containsMatchIn(ReportMarkdown.render(full)))
    }
}
