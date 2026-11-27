package nl.vintik.examspector.eval.selection

import nl.vintik.examspector.eval.scenario.Scenario
import nl.vintik.examspector.eval.scenario.ScenarioKind
import nl.vintik.examspector.eval.scenario.SessionMode

/**
 * A selectable view over a fixture [Scenario]; it holds no parallel copy of scenario data.
 * A scenario belongs to the groups named by its kind (e.g. ADVERSARIAL) and its session group, if any.
 */
data class ScenarioRef(val scenario: Scenario) {
    val id: String get() = scenario.id
    val groups: Set<String> get() = setOfNotNull(scenario.kind.name, scenario.session.group)
}

/**
 * Selects scenarios by id (single scenario) and/or group (kind or session group). Empty criteria select everything.
 * When both are given, a scenario must match both. Matching is case-insensitive and exact.
 */
data class ScenarioFilter(
    val scenarioId: String? = null,
    val group: String? = null,
) {
    fun matches(scenario: ScenarioRef): Boolean =
        (scenarioId == null || scenario.id.equals(scenarioId, ignoreCase = true)) &&
            (group == null || scenario.groups.any { it.equals(group, ignoreCase = true) })

    fun select(scenarios: List<ScenarioRef>): List<ScenarioRef> = scenarios.filter(::matches)

    fun selectScenarios(scenarios: List<Scenario>): List<ScenarioRef> = select(scenarios.map(::ScenarioRef))

    companion object {
        const val SCENARIO_VARIABLE = "EVAL_SCENARIO"
        const val GROUP_VARIABLE = "EVAL_GROUP"

        fun fromEnvironment(env: Map<String, String>): ScenarioFilter = ScenarioFilter(
            scenarioId = env[SCENARIO_VARIABLE]?.trim()?.takeIf { it.isNotEmpty() },
            group = env[GROUP_VARIABLE]?.trim()?.takeIf { it.isNotEmpty() },
        )
    }
}

/** Number of repeats per scenario. Default 3; invalid configuration is rejected, never silently defaulted. */
@JvmInline
value class RepeatCount private constructor(val value: Int) {
    companion object {
        const val DEFAULT = 3
        const val VARIABLE = "EVAL_ITERATIONS"

        fun of(value: Int): Result<RepeatCount> =
            if (value >= 1) Result.success(RepeatCount(value))
            else Result.failure(IllegalArgumentException("Repeat count must be at least 1, was $value"))

        fun fromEnvironment(env: Map<String, String>): Result<RepeatCount> =
            explicitFromEnvironment(env).map { it ?: RepeatCount(DEFAULT) }

        /** The operator's explicit `EVAL_ITERATIONS`, or `null` when unset or blank. Invalid values are rejected. */
        fun explicitFromEnvironment(env: Map<String, String>): Result<RepeatCount?> {
            val raw = env[VARIABLE]?.trim()?.takeIf { it.isNotEmpty() } ?: return Result.success(null)
            val parsed = raw.toIntOrNull()
                ?: return Result.failure(IllegalArgumentException("$VARIABLE must be an integer, was '$raw'"))
            return of(parsed)
        }
    }
}

/**
 * How many repeats each scenario gets. Precedence, highest first:
 * 1. an explicit `EVAL_ITERATIONS` (the operator's run-time cost control, applies to every scenario);
 * 2. the scenario's own `repeats`;
 * 3. [RepeatCount.DEFAULT] (3).
 */
data class RepeatPolicy(val explicit: RepeatCount? = null) {
    fun forScenario(scenario: Scenario): Result<RepeatCount> = when {
        explicit != null -> Result.success(explicit)
        scenario.repeats != null -> RepeatCount.of(scenario.repeats)
        else -> RepeatCount.of(RepeatCount.DEFAULT)
    }

    companion object {
        fun fromEnvironment(env: Map<String, String>): Result<RepeatPolicy> =
            RepeatCount.explicitFromEnvironment(env).map(::RepeatPolicy)
    }
}

/**
 * One scenario run: scenario id plus 1-based repeat number, used to correlate results and spans.
 *
 * [sessionKey] is a local grouping key, never a session id: the eval layer supplies no session id, and
 * the server generates the real one. Two entries with the same key are meant to share one session;
 * that only happens for [ScenarioKind.MULTI_TURN] scenarios that name the same session group, and only
 * within the same repeat number, so repeats never contaminate each other.
 */
data class RunPlanEntry(val scenario: ScenarioRef, val repeat: Int, val of: Int) {
    val sharesSession: Boolean
        get() = scenario.scenario.let {
            it.kind == ScenarioKind.MULTI_TURN && it.session.mode == SessionMode.SHARED && !it.session.group.isNullOrBlank()
        }

    val sessionKey: String
        get() = if (sharesSession) "group:${scenario.scenario.session.group}#$repeat" else "${scenario.id}#$repeat"
}

object RunPlan {
    /** Every selected scenario gets the same [repeats]. */
    fun build(scenarios: List<ScenarioRef>, filter: ScenarioFilter, repeats: RepeatCount): List<RunPlanEntry> =
        build(scenarios, filter, RepeatPolicy(repeats))

    /**
     * Each selected scenario gets the repeats [policy] resolves for it. Entries sharing a session come out
     * adjacent, ordered by repeat and then scenario id, so a shared group runs in id order within a repeat.
     * Everything else keeps its scenario-major order.
     */
    fun build(scenarios: List<ScenarioRef>, filter: ScenarioFilter, policy: RepeatPolicy): List<RunPlanEntry> {
        val entries = filter.select(scenarios).flatMap { s ->
            val count = policy.forScenario(s.scenario).getOrThrow().value
            (1..count).map { RunPlanEntry(s, it, count) }
        }
        val emitted = mutableSetOf<String>()
        return entries.flatMap { entry ->
            if (!entry.sharesSession) listOf(entry)
            else if (!emitted.add(entry.sessionKey)) emptyList()
            else entries.filter { it.sessionKey == entry.sessionKey }.sortedBy { it.scenario.id }
        }
    }

    /** Entries grouped by session key, in plan order. A key with several entries is a shared session. */
    fun sessions(plan: List<RunPlanEntry>): Map<String, List<RunPlanEntry>> = plan.groupBy { it.sessionKey }
}
