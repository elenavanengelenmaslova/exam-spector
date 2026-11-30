package nl.vintik.examspector.eval.calibration

import nl.vintik.examspector.eval.judge.JudgeRubricLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Start conditions of the remote judge calibration. Pure: nothing is called and nothing is spent. */
class CalibrationRunGateTest {
    private val tuning = mapOf(
        "EVAL_JUDGE_CALIBRATION_ENABLED" to "true",
        "EVAL_CALIBRATION_SET" to "v2",
        "EVAL_RUBRIC" to "judge-rubric-v3",
        "EVAL_HELD_OUT_COMPARE" to "false",
    )
    private val comparison = tuning + mapOf("EVAL_HELD_OUT_COMPARE" to "true", "EVAL_RUBRIC_BASELINE" to "judge-rubric-v2")

    private fun problems(env: Map<String, String>) = CalibrationRunGate.problems(env)

    @Test
    fun `an empty environment refuses and names every missing setting`() {
        val p = problems(emptyMap())
        assertEquals(4, p.size, "$p")
        assertTrue(p.any { "EVAL_JUDGE_CALIBRATION_ENABLED" in it })
        assertTrue(p.any { "EVAL_CALIBRATION_SET must be set explicitly" in it })
        assertTrue(p.any { "EVAL_RUBRIC must name a recorded rubric" in it })
        assertTrue(p.any { "EVAL_HELD_OUT_COMPARE must be set explicitly" in it })
        assertTrue(checkNotNull(CalibrationRunGate.refusal(emptyMap())).endsWith("Nothing was called and nothing was spent."))
        assertNull(CalibrationRunGate.plan(emptyMap()))
    }

    @Test
    fun `complete settings give the tuning plan or the one comparison plan`() {
        assertNull(CalibrationRunGate.refusal(tuning))
        assertEquals(CalibrationRunPlan("v3", null, heldOutCompare = false), CalibrationRunGate.plan(tuning))
        assertNull(CalibrationRunGate.refusal(comparison))
        assertEquals(CalibrationRunPlan("v3", "v2", heldOutCompare = true), CalibrationRunGate.plan(comparison))
    }

    @Test
    fun `the retired schema-1 set and anything else but v2 are refused`() {
        assertTrue(problems(tuning + ("EVAL_CALIBRATION_SET" to "v1")).single().contains("retired from measurement"))
        assertTrue(problems(tuning + ("EVAL_CALIBRATION_SET" to "v3")).single().contains("must be v2"))
        assertTrue(problems(tuning + ("EVAL_JUDGE_CALIBRATION_ENABLED" to "yes")).single().contains("exactly \"true\""))
    }

    @Test
    fun `the rubric must be an explicit, recorded, hash-matching version`() {
        assertTrue(problems(tuning + ("EVAL_RUBRIC" to "v3")).single().contains("must look like judge-rubric-v3"))
        assertTrue(problems(tuning + ("EVAL_RUBRIC" to "judge-rubric-v8")).single().contains("not a recorded rubric"))
        assertTrue(CalibrationRunGate.problems(tuning) { false }.single().contains("not a recorded rubric"))
    }

    @Test
    fun `the mode must be explicit, and the baseline belongs to the comparison only`() {
        assertTrue(problems(tuning + ("EVAL_HELD_OUT_COMPARE" to "yes")).single().contains("EVAL_HELD_OUT_COMPARE must be set explicitly"))
        assertTrue(problems(tuning - "EVAL_HELD_OUT_COMPARE").single().contains("EVAL_HELD_OUT_COMPARE must be set explicitly"))
        assertTrue(problems(comparison - "EVAL_RUBRIC_BASELINE").single().contains("EVAL_RUBRIC_BASELINE must name a recorded rubric"))
        assertTrue(problems(comparison + ("EVAL_RUBRIC_BASELINE" to "judge-rubric-v3")).single().contains("must differ"))
        assertTrue(problems(tuning + ("EVAL_RUBRIC_BASELINE" to "judge-rubric-v2")).single().contains("only for EVAL_HELD_OUT_COMPARE=true"))
    }

    @Test
    fun `a judge model from the agent family is refused`() {
        assertTrue(problems(tuning + ("EVAL_JUDGE_MODEL_ID" to "eu.amazon.nova-pro-v1:0")).single().contains("EVAL_JUDGE_MODEL_ID"))
    }

    @Test
    fun `an empty set or a missing split is not ready, the shipped data is, and a rubric that does not judge the labelled criteria is refused`() {
        val plan = checkNotNull(CalibrationRunGate.plan(tuning))
        val v3 = JudgeRubricLoader.load("v3").rubric
        val empty = CriterionCalibrationSet(v3, emptyList(), emptyList())
        val noSplit = CriterionSplitResult(null, listOf(SplitProblem(CriterionSplitLoader.RESOURCE, "resource not found")))
        val notReady = CalibrationRunGate.readinessProblems(plan, empty, noSplit, listOf(v3))
        assertTrue(notReady.any { "has no examples yet" in it }, "$notReady")
        assertTrue(notReady.any { "split-v2.json is not usable" in it }, "$notReady")
        val set = CriterionCalibrationLoader.loadDefault()
        val split = CriterionSplitLoader.loadDefault(set)
        assertEquals(emptyList(), CalibrationRunGate.readinessProblems(plan, set, split, listOf(v3)))
        val v1 = CalibrationRunGate.readinessProblems(plan, set, split, listOf(JudgeRubricLoader.load("v1").rubric))
        assertTrue(v1.any { "judge-rubric-v1 does not judge exactly the criteria labelled under judge-rubric-v3" in it }, "$v1")
    }
}
