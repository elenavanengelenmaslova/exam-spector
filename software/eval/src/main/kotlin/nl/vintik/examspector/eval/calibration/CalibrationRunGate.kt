package nl.vintik.examspector.eval.calibration

import nl.vintik.examspector.eval.judge.JudgeModelPolicy
import nl.vintik.examspector.eval.judge.JudgeRubric
import nl.vintik.examspector.eval.judge.JudgeRubricLoader

/** What one approved calibration run does. Built only by [CalibrationRunGate.plan], so every field was explicit. */
data class CalibrationRunPlan(
    /** Rubric id as the loader takes it, e.g. `v3`. The rubric judged (tuning) or the "after" rubric (comparison). */
    val rubricId: String,
    /** The "before" rubric id of the held-out comparison; null for a tuning run. */
    val baselineRubricId: String?,
    /** True: consume the held-out set once for the rubric comparison. False: measure the tuning set only. */
    val heldOutCompare: Boolean,
)

/**
 * Start conditions for the remote judge calibration (`evalJudgeCalibration`). Pure on the environment map; the only
 * other input is whether a rubric id loads (a classpath read, default [JudgeRubricLoader]).
 *
 * Every run costs real judge calls, so nothing defaults: the calibration set, the rubric and the mode must all be
 * named. The schema-1 set is retired from measurement and refused.
 *
 * - `EVAL_JUDGE_CALIBRATION_ENABLED=true` (also the Gradle task gate)
 * - `EVAL_CALIBRATION_SET=v2`
 * - `EVAL_RUBRIC=judge-rubric-v3` (any recorded rubric judging the labelled criteria)
 * - `EVAL_HELD_OUT_COMPARE=false` (tuning set) or `true` (the one held-out comparison)
 * - with `EVAL_HELD_OUT_COMPARE=true` only: `EVAL_RUBRIC_BASELINE=judge-rubric-v2`, a different recorded rubric
 * - optional: `EVAL_JUDGE_MODEL_ID` (default gpt-oss-120b, checked by [JudgeModelPolicy]); price rates for cost
 */
object CalibrationRunGate {
    const val GATE_VARIABLE = "EVAL_JUDGE_CALIBRATION_ENABLED"
    const val SET_VARIABLE = "EVAL_CALIBRATION_SET"
    const val RUBRIC_VARIABLE = "EVAL_RUBRIC"
    const val BASELINE_RUBRIC_VARIABLE = "EVAL_RUBRIC_BASELINE"
    const val HELD_OUT_COMPARE_VARIABLE = "EVAL_HELD_OUT_COMPARE"
    const val CURRENT_SET = "v2"
    const val RETIRED_SET = "v1"

    private val defaultRubricLoads: (String) -> Boolean = { id -> runCatching { JudgeRubricLoader.load(id) }.isSuccess }

    /** Empty when the run may start; otherwise one fixed, content-free sentence per missing or wrong setting. */
    fun problems(env: Map<String, String>, rubricLoads: (String) -> Boolean = defaultRubricLoads): List<String> = buildList {
        if (env[GATE_VARIABLE]?.trim() != "true") add("$GATE_VARIABLE must be exactly \"true\"")
        when (val set = env[SET_VARIABLE]?.trim()) {
            CURRENT_SET -> Unit
            RETIRED_SET -> add("$SET_VARIABLE=$RETIRED_SET is retired from measurement (owner decision 2026-11-28: labels too vague); use $CURRENT_SET")
            null, "" -> add("$SET_VARIABLE must be set explicitly to $CURRENT_SET (cost control)")
            else -> add("$SET_VARIABLE must be $CURRENT_SET")
        }
        val rubricProblem = rubricProblem(env[RUBRIC_VARIABLE], RUBRIC_VARIABLE, rubricLoads)
        rubricProblem?.let(::add)
        val rubric = if (rubricProblem == null) env[RUBRIC_VARIABLE]?.trim() else null
        val compare = when (env[HELD_OUT_COMPARE_VARIABLE]?.trim()) {
            "true" -> true
            "false" -> false
            else -> {
                add("$HELD_OUT_COMPARE_VARIABLE must be set explicitly to true (consume the held-out set once) or false (tuning set only)")
                null
            }
        }
        val baseline = env[BASELINE_RUBRIC_VARIABLE]?.trim()?.takeIf { it.isNotEmpty() }
        when (compare) {
            true -> {
                val baselineProblem = rubricProblem(baseline, BASELINE_RUBRIC_VARIABLE, rubricLoads)
                baselineProblem?.let(::add)
                if (baselineProblem == null && rubric != null && baseline == rubric) add("$BASELINE_RUBRIC_VARIABLE must differ from $RUBRIC_VARIABLE")
            }
            false -> if (baseline != null) add("$BASELINE_RUBRIC_VARIABLE is only for $HELD_OUT_COMPARE_VARIABLE=true; unset it for a tuning run")
            null -> Unit
        }
        runCatching { JudgeModelPolicy.fromEnvironment(env) }
            .onFailure { add("${JudgeModelPolicy.JUDGE_MODEL_ENV} is not an approved judge model of a different family from the agent") }
    }

    fun refusal(env: Map<String, String>, rubricLoads: (String) -> Boolean = defaultRubricLoads): String? =
        problems(env, rubricLoads).takeIf { it.isNotEmpty() }
            ?.let { "Judge calibration not started: ${it.joinToString("; ")}. Nothing was called and nothing was spent." }

    /** The run plan, or null when [problems] is not empty. */
    fun plan(env: Map<String, String>, rubricLoads: (String) -> Boolean = defaultRubricLoads): CalibrationRunPlan? {
        if (problems(env, rubricLoads).isNotEmpty()) return null
        val compare = env.getValue(HELD_OUT_COMPARE_VARIABLE).trim() == "true"
        return CalibrationRunPlan(
            rubricId = checkNotNull(CriterionCalibrationLoader.rubricId(env.getValue(RUBRIC_VARIABLE))),
            baselineRubricId = if (compare) checkNotNull(CriterionCalibrationLoader.rubricId(env.getValue(BASELINE_RUBRIC_VARIABLE))) else null,
            heldOutCompare = compare,
        )
    }

    /**
     * Data checks after [plan], before any judge call: the schema-2 set and its split load cleanly, the side the run
     * reads is not empty, and every rubric to be used judges exactly the labelled criteria. Content-free messages.
     */
    fun readinessProblems(
        plan: CalibrationRunPlan,
        set: CriterionCalibrationSet,
        split: CriterionSplitResult,
        rubrics: List<JudgeRubric>,
    ): List<String> = buildList {
        if (set.problems.isNotEmpty()) {
            add("${CriterionCalibrationLoader.RESOURCE} has ${set.problems.size} problem(s): ${set.problems.joinToString { "${it.where}: ${it.message}" }}")
        }
        if (set.examples.isEmpty()) add("${CriterionCalibrationLoader.RESOURCE} has no examples yet")
        val loaded = split.split
        if (loaded == null) {
            add("${CriterionSplitLoader.RESOURCE} is not usable: ${split.problems.joinToString { "${it.where}: ${it.message}" }}")
        } else if (plan.heldOutCompare && loaded.heldOut.size == 0) {
            add("the held-out side of the split is empty")
        } else if (!plan.heldOutCompare && loaded.tuning.examples.isEmpty()) {
            add("the tuning side of the split is empty")
        }
        set.labelRubric?.let { labelRubric ->
            val labelled = labelRubric.criteria.map { it.id }.toSet()
            rubrics.filter { rubric -> rubric.criteria.map { it.id }.toSet() != labelled }.forEach {
                add("${it.version} does not judge exactly the criteria labelled under ${labelRubric.version}")
            }
        }
    }

    private fun rubricProblem(value: String?, variable: String, rubricLoads: (String) -> Boolean): String? {
        val version = value?.trim().orEmpty()
        if (version.isEmpty()) return "$variable must name a recorded rubric explicitly, e.g. judge-rubric-v3"
        val id = CriterionCalibrationLoader.rubricId(version) ?: return "$variable must look like judge-rubric-v3"
        return if (rubricLoads(id)) null else "$variable=$version is not a recorded rubric whose hash matches"
    }
}
