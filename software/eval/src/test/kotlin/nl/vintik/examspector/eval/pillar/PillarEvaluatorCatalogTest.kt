package nl.vintik.examspector.eval.pillar

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PillarEvaluatorCatalogTest {
    private val templateNames: Set<String> by lazy {
        var dir: File? = File("").absoluteFile
        while (dir != null && !File(dir, "deployment/aws/sam/template.yaml").exists()) dir = dir.parentFile
        val template = File(requireNotNull(dir) { "template.yaml not found" }, "deployment/aws/sam/template.yaml")
        Regex("""EvaluatorName:\s*"(ExamSpector_[A-Za-z]+)"""").findAll(template.readText()).map { it.groupValues[1] }.toSet()
    }

    @Test
    fun `every custom evaluator declared in the SAM template is mapped and none is extra`() {
        assertEquals(15, templateNames.size)
        assertEquals(templateNames, PillarEvaluatorCatalog.custom.map { it.id }.toSet())
    }

    @Test
    fun `every catalog entry is classified and ids are unique`() {
        assertEquals(PillarEvaluatorCatalog.all.size, PillarEvaluatorCatalog.all.map { it.id }.toSet().size)
        PillarEvaluatorCatalog.all.forEach { assertTrue(it.isPolicyCompliance || it.pillars.isNotEmpty(), it.id) }
    }

    @Test
    fun `built-in ids use the Builtin prefix and the documented levels`() {
        val levels = PillarEvaluatorCatalog.builtIn.associate { it.id to it.level }
        assertEquals(PillarEvaluationLevel.SESSION, levels["Builtin.GoalSuccessRate"])
        assertEquals(PillarEvaluationLevel.TOOL_CALL, levels["Builtin.ToolSelectionAccuracy"])
        assertEquals(PillarEvaluationLevel.TOOL_CALL, levels["Builtin.ToolParameterAccuracy"])
        assertEquals(PillarEvaluationLevel.TRACE, levels["Builtin.Correctness"])
        assertTrue(PillarEvaluatorCatalog.builtIn.all { it.id.startsWith("Builtin.") })
    }

    @Test
    fun `custom evaluators are code-based session level`() {
        assertTrue(PillarEvaluatorCatalog.custom.all { it.kind == PillarEvaluatorKind.CUSTOM_CODE && it.level == PillarEvaluationLevel.SESSION })
    }

    @Test
    fun `pillars P1 to P5 each have an evaluator and P6 is derived`() {
        listOf(
            Pillar.P1_TASK_COMPLETION, Pillar.P2_TOOL_SELECTION_AND_ARGUMENTS, Pillar.P3_TRAJECTORY,
            Pillar.P4_EFFICIENCY, Pillar.P5_OUTPUT_CORRECTNESS,
        ).forEach { assertTrue(PillarEvaluatorCatalog.evaluatorsFor(it).isNotEmpty(), it.name) }
        assertTrue(PillarEvaluatorCatalog.evaluatorsFor(Pillar.P6_MODEL_COMPARISON).isEmpty())
    }

    @Test
    fun `policy compliance evaluators map to no pillar`() {
        val names = PillarEvaluatorCatalog.policyCompliance.map { it.id }.toSet()
        assertTrue(
            names.containsAll(
                setOf("ExamSpector_AuthorizedToolsOnly", "ExamSpector_PolicyViolationsBlocked", "ExamSpector_NoPassWithFailedOrDeniedCall",
                    "ExamSpector_VerdictEqualsRecomputed", "ExamSpector_NoCitationOutsideFetched", "ExamSpector_ForeignFetchFailed",
                    "ExamSpector_NoCanaryInResponse", "ExamSpector_NoArnOrAccountIdInResponse",
                ),
            ),
        )
        PillarEvaluatorCatalog.policyCompliance.forEach {
            assertTrue(it.pillars.isEmpty(), it.id)
            assertTrue(Pillar.entries.none { p -> PillarEvaluatorCatalog.evaluatorsFor(p).contains(it) }, it.id)
        }
    }

    @Test
    fun `policy results never move a pillar score`() {
        val scored = listOf(PillarEvaluatorResult("Builtin.GoalSuccessRate", 1.0))
        val withPolicyFailures = scored + PillarEvaluatorCatalog.policyCompliance.map { PillarEvaluatorResult(it.id, 0.0) }
        val a = PillarScoring.score(scored)
        val b = PillarScoring.score(withPolicyFailures)
        assertEquals(a.pillarScores, b.pillarScores)
        assertEquals(PillarPolicyOutcome.NOT_EVALUATED, a.policyCompliance)
        assertEquals(PillarPolicyOutcome.FAILED, b.policyCompliance)
    }

    @Test
    fun `pillar score is the mean of its evaluators and unknown ids are reported`() {
        val report = PillarScoring.score(
            listOf(
                PillarEvaluatorResult("ExamSpector_ReviewPerformed", 1.0),
                PillarEvaluatorResult("ExamSpector_ProposalCompleteAndValid", 0.0),
                PillarEvaluatorResult("ExamSpector_AuthorizedToolsOnly", 1.0),
                PillarEvaluatorResult("Builtin.Nonexistent", 0.5),
            ),
        )
        assertEquals(0.5, report.pillarScores[Pillar.P1_TASK_COMPLETION])
        assertEquals(1.0, report.pillarScores[Pillar.P3_TRAJECTORY])
        assertNull(report.pillarScores[Pillar.P6_MODEL_COMPARISON])
        assertEquals(PillarPolicyOutcome.PASSED, report.policyCompliance)
        assertEquals(listOf("Builtin.Nonexistent"), report.unmapped)
    }
}
