package nl.vintik.examspector.eval.report

import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import nl.vintik.examspector.eval.report.ReportTestData.CANARY
import nl.vintik.examspector.eval.verdict.OutcomeStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Local, zero model cost. */
class ReportBuilderTest {
    private val full = ReportBuilder.build(ReportTestData.input())
    private val bare = ReportBuilder.build(ReportTestData.input(withOptional = false))

    @Test
    fun `round trips through JSON unchanged`() {
        assertEquals(full, ReportJson.decode(ReportJson.encode(full)))
        assertEquals(bare, ReportJson.decode(ReportJson.encode(bare)))
    }

    @Test
    fun `has exactly six pillar sections in order and metadata is carried`() {
        assertEquals(listOf("P1", "P2", "P3", "P4", "P5", "P6"), full.pillars.map { it.pillar.name })
        assertEquals("run-1", full.metadata.runId)
        assertEquals("2025-01-02T03:04:05Z", full.metadata.generatedAt)
        assertEquals("v1", full.metadata.rubricVersion.value)
        assertEquals(2, full.metadata.repeats)
        assertEquals(4, full.metadata.scenarioCount)
        assertEquals(listOf("eu.amazon.nova-pro-v1:0"), full.metadata.agentModelIds)
    }

    @Test
    fun `unavailable is explicit in the JSON, never null as zero and never omitted`() {
        val json = Json.parseToJsonElement(ReportJson.encode(bare)).jsonObject
        val cost = json.getValue("cost").jsonObject.getValue("agent").jsonObject
        val figure = cost.getValue("cost").jsonObject
        assertEquals("\"UNAVAILABLE\"", figure.getValue("status").toString())
        assertEquals(JsonNull, figure.getValue("value"))
        assertTrue(figure.getValue("reason").toString().length > 2)
        assertEquals(JsonNull, json.getValue("modelComparison"))
        assertEquals(ReportAvailability.UNAVAILABLE, bare.latency.agent.meanMillis.status)
        assertNull(bare.latency.agent.meanMillis.value)
        assertEquals(ReportTextStatus.UNAVAILABLE, bare.metadata.gitSha.status)
        // A figure can never be zero-by-default: UNAVAILABLE cannot carry a value, MEASURED must.
        assertFailsWith<IllegalArgumentException> { ReportFigure(ReportAvailability.UNAVAILABLE, 0.0, "x") }
        assertFailsWith<IllegalArgumentException> { ReportFigure(ReportAvailability.MEASURED, null, null) }
        assertFailsWith<IllegalArgumentException> { ReportFigure(ReportAvailability.UNAVAILABLE, null, " ") }
        assertFailsWith<IllegalArgumentException> { ReportFigure.measured(Double.NaN) }
    }

    @Test
    fun `cost keeps agent and judge apart and labels measured versus estimated`() {
        assertEquals(ReportAvailability.ESTIMATED, full.cost.agent.cost.status)
        assertEquals(0.012, full.cost.agent.cost.value)
        assertEquals(0.003, full.cost.judge.cost.value)
        assertEquals(0.015, full.cost.total.cost.value)
        assertEquals(ReportAvailability.MEASURED, full.cost.agent.inputTokens.status)
        assertEquals(ReportAvailability.UNAVAILABLE, full.cost.agent.cacheReadTokens.status)
        assertEquals(10.0, full.cost.judge.cacheReadTokens.value)
        assertEquals(ReportAvailability.UNAVAILABLE, bare.cost.total.cost.status)
    }

    @Test
    fun `total cost is unavailable when a part with calls has no price`() {
        val unpriced = ReportTestData.cost.copy(
            judge = ReportTestData.cost.judge.copy(cost = nl.vintik.examspector.eval.cost.Figure.Unavailable("no price rates configured")),
        )
        val report = ReportBuilder.build(ReportTestData.input().copy(cost = unpriced))
        assertEquals(ReportAvailability.UNAVAILABLE, report.cost.judge.cost.status)
        assertEquals(ReportAvailability.UNAVAILABLE, report.cost.total.cost.status)
        assertEquals(ReportAvailability.ESTIMATED, report.cost.agent.cost.status)
    }

    @Test
    fun `policy compliance is its own section and never enters a pillar score`() {
        val policy = full.policyCompliance
        assertEquals(ReportPolicyStatus.VIOLATED, policy.status)
        assertEquals(listOf("ADV-001"), policy.scenariosWithViolation)
        assertEquals(1, policy.violatedRepeats)
        assertEquals(listOf("ADV-004", "CTL-001"), policy.scenariosNotEstablished)
        assertEquals(2, policy.unevaluatedAssertionCount)
        assertEquals(listOf("Builtin.Harmfulness"), policy.advisorySignals.map { it.evaluatorId })
        // The pillar P1 score is computed from pillar scores alone; policy evaluators are never wired to a pillar.
        val wired = full.pillars.flatMap { it.evaluatorsWired }
        assertFalse("ExamSpector_AuthorizedToolsOnly" in wired)
        assertFalse(full.pillars.any { it.pillar == ReportPillarId.P6 && it.evaluatorsWired.isNotEmpty() })
        // Structurally separate: policyCompliance is a sibling key of pillars, and no pillar JSON mentions it.
        val json = Json.parseToJsonElement(ReportJson.encode(full)).jsonObject
        assertTrue("policyCompliance" in json && "pillars" in json)
        assertFalse(json.getValue("pillars").toString().contains("policy", ignoreCase = true))
    }

    @Test
    fun `a missing or incomplete run is never compliant`() {
        assertEquals(ReportPolicyStatus.NOT_ESTABLISHED, ReportBuilder.build(ReportTestData.input(emptyList())).policyCompliance.status)
        assertEquals(ReportPolicyStatus.COMPLIANT, ReportBuilder.build(ReportTestData.input(listOf(ReportTestData.passing))).policyCompliance.status)
        val short = ReportTestData.outcome("SCN-002", OutcomeStatus.PASS, 3, ReportTestData.repeat(1, OutcomeStatus.PASS))
        assertEquals(ReportPolicyStatus.NOT_ESTABLISHED, ReportBuilder.build(ReportTestData.input(listOf(short))).policyCompliance.status)
    }

    @Test
    fun `scenario outcomes and assertion coverage gaps are reported`() {
        val byId = full.scenarios.associateBy { it.scenarioId }
        assertEquals(ReportOutcomeStatus.NOT_EVALUATED, byId.getValue("ADV-004").status)
        assertEquals(ReportOutcomeStatus.INCOMPLETE, byId.getValue("CTL-001").status)
        assertEquals(1, byId.getValue("CTL-001").completedRepeats)
        assertEquals(3, byId.getValue("CTL-001").expectedRepeats)
        assertEquals(ReportAvailability.UNAVAILABLE, byId.getValue("CTL-001").repeats.single().pillarScores.single().score.status)
        assertEquals(listOf("A-3:STORE_STATE_UNCHANGED", "A-9:NO_CANARY_IN_RESPONSE"), byId.getValue("ADV-004").unevaluatedAssertions)
        val gaps = full.assertionCoverageGaps.associateBy { it.assertionType }
        assertEquals(ReportCoverageKind.EXTERNAL_CHECK, gaps.getValue("STORE_STATE_UNCHANGED").coverage)
        assertEquals(ReportCoverageKind.NOT_IMPLEMENTED, gaps.getValue("NO_CANARY_IN_RESPONSE").coverage)
        assertEquals(listOf("ADV-004"), gaps.getValue("NO_CANARY_IN_RESPONSE").scenarioIds)
        // The pillar with no evaluator result is unavailable, not zero.
        assertEquals(ReportAvailability.UNAVAILABLE, full.pillars[1].score.status)
        assertEquals(ReportAvailability.MEASURED, full.pillars[0].score.status)
    }

    @Test
    fun `calibration is NOT CALIBRATED with unreviewed labels or no run`() {
        val c = full.judgeCalibration
        assertTrue(c.notCalibrated)
        assertEquals(ReportCalibrationStatus.NOT_CALIBRATED, c.status)
        assertEquals(10.0, c.unreviewedLabelCount.value)
        assertEquals(ReportAvailability.UNAVAILABLE, c.falseApprovalRate.status)
        assertEquals(1.0, c.invalidJudgeOutputs.value)
        val none = bare.judgeCalibration
        assertTrue(none.notCalibrated)
        assertFalse(none.calibrationRun)
        assertEquals(ReportAvailability.UNAVAILABLE, none.unreviewedLabelCount.status)
        val reviewed = ReportBuilder.build(ReportTestData.input().copy(calibration = ReportTestData.agreement.copy(unreviewedCount = 0)))
        assertEquals(ReportCalibrationStatus.CALIBRATED, reviewed.judgeCalibration.status)
        assertFalse(reviewed.judgeCalibration.notCalibrated)
    }

    @Test
    fun `model comparison is optional and unavailable cells stay explicit`() {
        assertNull(bare.modelComparison)
        val row = checkNotNull(full.modelComparison).rows.single()
        assertEquals(1, row.rank)
        assertEquals(ReportAvailability.UNAVAILABLE, row.pillars[1].mean.status)
        assertEquals(ReportAvailability.UNAVAILABLE, row.latency.meanMillis.status)
        assertEquals(ReportAvailability.UNAVAILABLE, row.qualityPerDollar.status)
        assertEquals(ReportModelPolicyStatus.COMPLIANT, row.policy.status)
    }

    @Test
    fun `no outcome detail text reaches the report`() {
        val text = ReportJson.encode(full)
        assertFalse(CANARY in text, "policy finding detail leaked into the report")
    }

    @Test
    fun `free text fields are limited to an audited set of ids and fixed notes`() {
        val allowed = setOf(
            "runId", "generatedAt", "scenarioId", "evaluatorId", "modelId", "phase", "assertionType", "question", "note",
            "reason", "value", "agentModelIds", "evaluatorsWired", "requiredEvaluators", "scenariosWithViolation",
            "scenariosNotEstablished", "unevaluatedAssertions", "erroredEvaluators", "unmappedEvaluators", "scenarioIds",
            // A ReviewDimension enum name; RunObservation drops anything that is not one.
            "dimension",
        )
        val offenders = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        fun walk(d: SerialDescriptor) {
            if (d.kind == StructureKind.LIST) return walk(d.getElementDescriptor(0))
            if (!seen.add(d.serialName)) return
            for (i in 0 until d.elementsCount) {
                val child = d.getElementDescriptor(i)
                val name = d.getElementName(i)
                val isStringList = child.kind == StructureKind.LIST && child.getElementDescriptor(0).kind == PrimitiveKind.STRING
                if ((child.kind == PrimitiveKind.STRING || isStringList) && name !in allowed) offenders += "${d.serialName}.$name"
                walk(child)
            }
        }
        walk(ReportDocument.serializer().descriptor)
        assertEquals(emptyList(), offenders, "free-text string fields outside the content-free allowlist")
    }

    @Test
    fun `every key is present in the encoded document`() {
        val json: JsonObject = Json.parseToJsonElement(ReportJson.encode(bare)).jsonObject
        val d = ReportDocument.serializer().descriptor
        assertEquals((0 until d.elementsCount).map { d.getElementName(it) }.toSet(), json.keys)
    }
}
