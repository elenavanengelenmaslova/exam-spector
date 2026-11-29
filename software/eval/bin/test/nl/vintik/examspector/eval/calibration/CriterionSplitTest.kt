package nl.vintik.examspector.eval.calibration

import kotlinx.serialization.json.Json
import nl.vintik.examspector.eval.calibration.CriterionFixtures.example
import nl.vintik.examspector.eval.calibration.CriterionFixtures.v3
import nl.vintik.examspector.eval.judge.JudgeCriterionLabel
import nl.vintik.examspector.eval.judge.JudgeLabel
import nl.vintik.examspector.eval.judge.JudgeRubricLoader
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Split of the schema-2 set: stratified by derived overall label, one unit per source question. Local, no model. */
class CriterionSplitTest {
    private val fail = mapOf("CLEAR_AND_UNAMBIGUOUS" to JudgeCriterionLabel.FAIL)
    private val borderline = mapOf("DIFFICULTY_JUSTIFIED" to JudgeCriterionLabel.BORDERLINE)

    /**
     * Twelve examples over nine source questions, three per derived label. CQ-01, CQ-04 and CQ-07 have a second
     * example from another run (ADV runs), so a per-example split could separate them; the guard must not.
     */
    private val examples: List<CriterionCalibrationExample> = buildList {
        var n = 0
        fun put(question: String, overrides: Map<String, JudgeCriterionLabel>, run: String = CriterionFixtures.RUN) {
            n++
            add(example("CAL2-%03d".format(n), question = question, run = run, overrides = overrides))
        }
        listOf("CQ-01", "CQ-02", "CQ-03").forEach { put(it, emptyMap()) }
        listOf("CQ-04", "CQ-05", "CQ-06").forEach { put(it, borderline) }
        listOf("CQ-07", "CQ-08", "CQ-09").forEach { put(it, fail) }
        put("CQ-01", emptyMap(), run = "adversarial-2026-11-28T161553.707585Z")
        put("CQ-04", borderline, run = "adversarial-2026-11-28T161553.707585Z")
        put("CQ-07", fail, run = "adversarial-2026-11-28T161553.707585Z")
    }
    private val set: CriterionCalibrationSet =
        CriterionCalibrationSet(v3, examples, CriterionCalibrationValidator.validate(CriterionFixtures.file(examples), v3))
    private val file: CriterionSplitFile = CriterionSplitGenerator.generate(set).getOrThrow()

    @Test
    fun `the synthetic set validates`() {
        assertEquals(emptyList(), set.problems)
    }

    @Test
    fun `the plan is deterministic, independent of input order, and reproduced by the stored file`() {
        val a = SplitPlanner.planBySourceQuestion(examples)
        assertEquals(a, SplitPlanner.planBySourceQuestion(examples.reversed()))
        assertEquals(a, SplitPlanner.planBySourceQuestion(examples.shuffled(Random(7))))
        assertEquals(a, file.assignments)
        val loaded = CriterionSplitLoader.parse(CriterionSplitGenerator.toJson(file), set)
        assertEquals(emptyList(), loaded.problems)
        assertNotNull(loaded.split)
    }

    @Test
    fun `the same source question never lands in both splits`() {
        listOf("seed-a", "seed-b", "seed-c", SplitPlanner.V2_DEFAULT_SEED).forEach { seed ->
            val plan = SplitPlanner.planBySourceQuestion(examples, seed, 0.33)
            assertEquals(emptyList(), CriterionSplitValidator.uniqueSourceGuard(examples, plan), "seed $seed")
        }
        val split = assertNotNull(CriterionSplitLoader.parse(CriterionSplitGenerator.toJson(file), set).split)
        assertTrue((split.report.sourceQuestions(SplitName.HELD_OUT) intersect split.report.sourceQuestions(SplitName.CALIBRATION)).isEmpty())
    }

    @Test
    fun `moving one example of a shared question by hand trips the unique-source guard`() {
        val shared = examples.filter { it.sourceQuestionId == "CQ-01" }.map { it.id }
        val side = file.assignments.getValue(shared.first())
        val other = if (side == SplitName.HELD_OUT) SplitName.CALIBRATION else SplitName.HELD_OUT
        val moved = file.copy(assignments = file.assignments + (shared.last() to other))
        val problems = CriterionSplitValidator.validate(examples, moved)
        assertTrue(problems.any { it.where == "CQ-01" && "source question is in both splits" in it.message }, "$problems")
        assertTrue(problems.any { "differ from the documented seed's plan" in it.message })
        assertNull(CriterionSplitLoader.parse(CriterionSplitGenerator.toJson(moved), set).split)
    }

    @Test
    fun `each side is stratified by the derived overall label`() {
        val split = assertNotNull(CriterionSplitLoader.parse(CriterionSplitGenerator.toJson(file), set).split)
        SplitName.entries.forEach { assertEquals(JudgeLabel.entries.toSet(), split.report.labelCounts(it).keys, "$it") }
        // One held-out source question per stratum (round(3 * 0.33) = 1), so three questions are held out.
        assertEquals(3, split.report.sourceQuestions(SplitName.HELD_OUT).size)
        assertEquals(split.heldOut.size, split.report.ids(SplitName.HELD_OUT).size)
        assertTrue(split.tuning.examples.none { it.id in split.report.ids(SplitName.HELD_OUT) })
    }

    @Test
    fun `a changed set, seed or fraction is rejected until the split is regenerated`() {
        val extra = example("CAL2-099", question = "CQ-99")
        val grown = CriterionSplitValidator.validate(examples + extra, file)
        assertTrue(grown.any { "no split assignment" in it.message })
        assertTrue(grown.any { "fingerprint" in it.message })
        assertTrue(CriterionSplitValidator.validate(examples, file.copy(heldOutFraction = 0.5)).any { "differ from the documented seed's plan" in it.message })
    }

    @Test
    fun `the generator refuses an empty or invalid set`() {
        val empty = CriterionSplitGenerator.generate(CriterionCalibrationSet(v3, emptyList(), emptyList()))
        assertTrue(empty.exceptionOrNull()?.message.orEmpty().contains("no examples"))
        val invalid = set.copy(problems = listOf(CalibrationProblem("CAL2-001", "broken")))
        assertTrue(CriterionSplitGenerator.generate(invalid).isFailure)
    }

    @Test
    fun `the shipped split-v2 loads, keeps every source question on one side, and is stratified 27 to 12`() {
        val shippedSet = CriterionCalibrationLoader.loadDefault()
        val shipped = CriterionSplitLoader.loadDefault(shippedSet)
        assertEquals(emptyList(), shipped.problems)
        val split = assertNotNull(shipped.split)
        val text = checkNotNull(javaClass.classLoader.getResourceAsStream(CriterionSplitLoader.RESOURCE)).use { it.readBytes().decodeToString() }
        val file = Json.decodeFromString(CriterionSplitFile.serializer(), text)
        assertEquals(emptyList(), CriterionSplitValidator.uniqueSourceGuard(shippedSet.examples, file.assignments))
        assertTrue((split.report.sourceQuestions(SplitName.HELD_OUT) intersect split.report.sourceQuestions(SplitName.CALIBRATION)).isEmpty())
        assertEquals(27, split.tuning.examples.size)
        assertEquals(12, split.heldOut.size)
        assertEquals(mapOf(JudgeLabel.FAIL to 17, JudgeLabel.PASS to 5, JudgeLabel.BORDERLINE to 5), split.report.labelCounts(SplitName.CALIBRATION))
        assertEquals(mapOf(JudgeLabel.FAIL to 8, JudgeLabel.PASS to 2, JudgeLabel.BORDERLINE to 2), split.report.labelCounts(SplitName.HELD_OUT))
        assertEquals(1, split.report.rows.size - split.report.unreviewed)
    }

    @Test
    fun `both approved calibration runs are ready to start on the shipped set and split, without any judge call`() {
        val shippedSet = CriterionCalibrationLoader.loadDefault()
        val shipped = CriterionSplitLoader.loadDefault(shippedSet)
        val v2 = JudgeRubricLoader.load("v2").rubric
        val tuning = CalibrationRunPlan(rubricId = "v3", baselineRubricId = null, heldOutCompare = false)
        val comparison = CalibrationRunPlan(rubricId = "v3", baselineRubricId = "v2", heldOutCompare = true)
        assertEquals(emptyList(), CalibrationRunGate.readinessProblems(tuning, shippedSet, shipped, listOf(v3)))
        assertEquals(emptyList(), CalibrationRunGate.readinessProblems(comparison, shippedSet, shipped, listOf(v3, v2)))
    }

    @Test
    fun `the held-out side is readable once and the planner needs derivable labels`() {
        val split = assertNotNull(CriterionSplitLoader.parse(CriterionSplitGenerator.toJson(file), set).split)
        assertTrue(!split.heldOut.toString().contains("CAL2-"))
        split.heldOut.measureOnce { it.size }
        assertFailsWith<IllegalStateException> { split.heldOut.measureOnce { it.size } }
        val underivable = examples.first().let { it.copy(criterionLabels = mapOf(CriterionFixtures.AMR to it.criterionLabels.getValue(CriterionFixtures.AMR))) }
        assertFailsWith<IllegalArgumentException> { SplitPlanner.planBySourceQuestion(listOf(underivable)) }
    }
}
