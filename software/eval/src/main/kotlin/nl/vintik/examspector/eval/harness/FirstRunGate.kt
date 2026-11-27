package nl.vintik.examspector.eval.harness

import nl.vintik.examspector.eval.selection.RepeatCount
import nl.vintik.examspector.eval.selection.ScenarioFilter

/**
 * Preconditions of the FIRST real run against the deployed stack (docs/testing.md, "First live run").
 *
 * The first run is deliberately the smallest possible one: scenario SCN-001, one repeat. It must be selected
 * explicitly, so a stray `evalAgent` with default settings (all scenarios x 3 repeats) can never become the first
 * paid run. Pure and local: it reads a map, calls nothing, and never echoes a value (only variable names).
 */
object FirstRunGate {
    const val SCENARIO_ID = "SCN-001"
    const val REPEATS = 1
    const val GATE_VARIABLE = "EVAL_AGENT_ENABLED"
    const val API_BASE_URL_VARIABLE = "EVAL_API_BASE_URL"

    /** Empty when the run may start; otherwise one fixed, content-free sentence per missing or wrong setting. */
    fun problems(env: Map<String, String>): List<String> = buildList {
        if (env[GATE_VARIABLE]?.trim() != "true") add("$GATE_VARIABLE must be exactly \"true\"")
        if (env[ScenarioFilter.SCENARIO_VARIABLE]?.trim() != SCENARIO_ID) {
            add("${ScenarioFilter.SCENARIO_VARIABLE} must be $SCENARIO_ID (the first run is one named scenario)")
        }
        val iterations = RepeatCount.explicitFromEnvironment(env).getOrNull()?.value
        if (iterations != REPEATS) add("${RepeatCount.VARIABLE} must be $REPEATS (the first run is one repeat)")
        if (!env[API_BASE_URL_VARIABLE].orEmpty().trim().startsWith("https://")) {
            add("$API_BASE_URL_VARIABLE must be set to the deployed https API origin plus stage")
        }
        val ids = EvaluatorIdMap.parse(env[EvaluatorIdMap.VARIABLE])
        if (ids.isFailure) {
            add("${EvaluatorIdMap.VARIABLE} is malformed: ${ids.exceptionOrNull()?.message}")
        } else if (EvaluatorIdMap.missing(ids.getOrThrow()).isNotEmpty()) {
            add("${EvaluatorIdMap.VARIABLE} must map every custom evaluator name to its deployed id (the Evaluate API accepts ids, never names); ${EvaluatorIdMap.missing(ids.getOrThrow()).size} missing")
        }
        if (!env[ScenarioFilter.GROUP_VARIABLE].isNullOrBlank()) add("${ScenarioFilter.GROUP_VARIABLE} must be unset for the first run")
    }

    /** The failure text for a blocked start, or null when the run may start. */
    fun refusal(env: Map<String, String>): String? =
        problems(env).takeIf { it.isNotEmpty() }
            ?.let { "First live run not started: ${it.joinToString("; ")}. Nothing was called and nothing was spent. See docs/testing.md, \"First live run\"." }
}
