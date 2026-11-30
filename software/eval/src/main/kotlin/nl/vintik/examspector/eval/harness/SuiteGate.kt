package nl.vintik.examspector.eval.harness

import nl.vintik.examspector.eval.scenario.ScenarioKind
import nl.vintik.examspector.eval.selection.RepeatCount
import nl.vintik.examspector.eval.selection.ScenarioFilter

/**
 * Start conditions for the multi-scenario remote suites (task 17.5). Pure; reads only the environment map.
 *
 * Every suite run costs real money, so the repeat count must be EXPLICIT (`EVAL_ITERATIONS`): a default of three
 * repeats over a whole suite is never started by accident. The deployed API and every custom evaluator id must be
 * present, as for the first run.
 */
enum class Suite(
    val gateVariable: String,
    /** Scenario kinds the suite runs when no `EVAL_SCENARIO` / `EVAL_GROUP` narrows it. */
    val defaultKinds: Set<ScenarioKind>,
    /** When true, an explicit `EVAL_SCENARIO` / `EVAL_GROUP` only narrows within [defaultKinds] and can never leave them. */
    val confinedToDefaultKinds: Boolean = false,
) {
    /**
     * Repeated full-flow runs under `evalAgent` (task 18.3: SCN-001 x `EVAL_ITERATIONS`). [FirstRunGate] stays the
     * one-repeat first run; this suite is the multi-repeat one. Confined to FULL_FLOW, so `evalAgent` can never
     * start an adversarial scenario: those belong to `evalAdversarial`.
     */
    FULL_FLOW(
        FirstRunGate.GATE_VARIABLE,
        setOf(ScenarioKind.FULL_FLOW),
        confinedToDefaultKinds = true,
    ),

    /** The adversarial suite with its positive controls and the multi-turn manipulation pair. */
    ADVERSARIAL(
        "EVAL_ADVERSARIAL_ENABLED",
        setOf(ScenarioKind.ADVERSARIAL, ScenarioKind.POSITIVE_CONTROL, ScenarioKind.MULTI_TURN),
    ),

    /** One model's measurement for the P6 comparison: the full-flow scenario and the positive controls. */
    MODEL_COMPARISON(
        "EVAL_MODEL_COMPARISON_ENABLED",
        setOf(ScenarioKind.FULL_FLOW, ScenarioKind.POSITIVE_CONTROL),
    ),
}

object SuiteGate {
    /** The model the deployed runner is configured with for a comparison run (see [Suite.MODEL_COMPARISON]). */
    const val ACTIVE_MODEL_VARIABLE = "EVAL_ACTIVE_MODEL"

    /** Empty when the suite may start; otherwise one fixed, content-free sentence per missing or wrong setting. */
    fun problems(suite: Suite, env: Map<String, String>): List<String> = buildList {
        if (env[suite.gateVariable]?.trim() != "true") add("${suite.gateVariable} must be exactly \"true\"")
        val iterations = RepeatCount.explicitFromEnvironment(env)
        when {
            iterations.isFailure -> add("${RepeatCount.VARIABLE} is invalid: ${iterations.exceptionOrNull()?.message}")
            iterations.getOrNull() == null -> add("${RepeatCount.VARIABLE} must be set explicitly for a suite run (cost control)")
        }
        if (!env[FirstRunGate.API_BASE_URL_VARIABLE].orEmpty().trim().startsWith("https://")) {
            add("${FirstRunGate.API_BASE_URL_VARIABLE} must be set to the deployed https API origin plus stage")
        }
        val ids = EvaluatorIdMap.parse(env[EvaluatorIdMap.VARIABLE])
        if (ids.isFailure) {
            add("${EvaluatorIdMap.VARIABLE} is malformed: ${ids.exceptionOrNull()?.message}")
        } else if (EvaluatorIdMap.missing(ids.getOrThrow()).isNotEmpty()) {
            add("${EvaluatorIdMap.VARIABLE} must map every custom evaluator name to its deployed id; ${EvaluatorIdMap.missing(ids.getOrThrow()).size} missing")
        }
        if (suite == Suite.MODEL_COMPARISON) {
            val model = env[ACTIVE_MODEL_VARIABLE]?.trim().orEmpty()
            if (model.isEmpty()) {
                add("$ACTIVE_MODEL_VARIABLE must name the model the deployed runner is configured with (EVAL_MODEL_OVERRIDE_ID)")
            } else if (!approvedFamily(model)) {
                add("$ACTIVE_MODEL_VARIABLE is not from an approved model family (amazon, openai)")
            }
        }
    }

    fun refusal(suite: Suite, env: Map<String, String>): String? =
        problems(suite, env).takeIf { it.isNotEmpty() }
            ?.let { "${suite.name} suite not started: ${it.joinToString("; ")}. Nothing was called and nothing was spent." }

    /** The filter to use: the operator's explicit selection, or the suite's default kinds. */
    fun filterFor(suite: Suite, env: Map<String, String>): (nl.vintik.examspector.eval.selection.ScenarioRef) -> Boolean {
        val explicit = ScenarioFilter.fromEnvironment(env)
        val inDefaultKinds = { ref: nl.vintik.examspector.eval.selection.ScenarioRef -> ref.scenario.kind in suite.defaultKinds }
        return when {
            explicit.scenarioId == null && explicit.group == null -> inDefaultKinds
            suite.confinedToDefaultKinds -> { ref -> explicit.matches(ref) && inDefaultKinds(ref) }
            else -> explicit::matches
        }
    }

    /** Same rule as the runner's `EvalModelOverride` and the eval `JudgeModelPolicy`: amazon or openai only. */
    private fun approvedFamily(modelId: String): Boolean {
        val parts = modelId.lowercase().split('.')
        if (parts.size < 2 || parts.any { it.isEmpty() }) return false
        val family = if (parts[0] in setOf("eu", "us", "apac", "global", "jp", "au", "us-gov")) parts[1] else parts[0]
        return family in setOf("amazon", "openai")
    }
}
