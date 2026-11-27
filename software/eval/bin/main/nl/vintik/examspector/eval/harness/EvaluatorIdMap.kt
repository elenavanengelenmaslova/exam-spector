package nl.vintik.examspector.eval.harness

import nl.vintik.examspector.eval.ondemand.OnDemandEvaluation
import nl.vintik.examspector.eval.pillar.PillarEvaluatorCatalog

/**
 * Maps the catalog's custom evaluator NAMES (`ExamSpector_ReviewPerformed`, the `EvaluatorName` in the SAM
 * template) to the deployed evaluator IDS the `Evaluate` API requires (`<name>-<10 characters>`, assigned by
 * AgentCore at creation). The catalog holds names; the API accepts only ids, so a custom evaluator can never be
 * called by its name. The mapping is supplied by the operator after deployment in `EVAL_EVALUATOR_IDS` as
 * `name=id,name=id,...`; nothing here looks anything up in AWS and no id is invented.
 *
 * Results come back under the deployed id; [canonicalName] maps them back to the catalog name so outcome
 * scoring (keyed by catalog name) recognises them.
 */
object EvaluatorIdMap {
    const val VARIABLE = "EVAL_EVALUATOR_IDS"

    private val DEPLOYED_SUFFIX = Regex("^(.+)-[a-zA-Z0-9]{10}$")

    /** Every custom evaluator name the catalog wires. */
    fun customNames(): List<String> = PillarEvaluatorCatalog.custom.map { it.id }

    /**
     * Parses `name=id` pairs. Fails on a malformed pair, an unknown name, an id that does not satisfy the API
     * pattern or does not start with its own name, or a duplicate name. Never echoes a value in the message.
     */
    fun parse(raw: String?): Result<Map<String, String>> = runCatching {
        val pairs = raw.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val names = customNames().toSet()
        val map = linkedMapOf<String, String>()
        pairs.forEachIndexed { index, pair ->
            val name = pair.substringBefore('=', "").trim()
            val id = pair.substringAfter('=', "").trim()
            require(name.isNotEmpty() && id.isNotEmpty()) { "entry ${index + 1} is not name=id" }
            require(name in names) { "entry ${index + 1} names an evaluator the catalog does not wire" }
            require(OnDemandEvaluation.EVALUATOR_ID.matches(id) && id.startsWith("$name-")) {
                "entry ${index + 1} is not a deployed id of its own evaluator (<name>-<10 characters>)"
            }
            require(map.put(name, id) == null) { "entry ${index + 1} repeats an evaluator name" }
        }
        map
    }

    /** Custom evaluator names with no deployed id in [map]. */
    fun missing(map: Map<String, String>): List<String> = customNames().filterNot { it in map }

    /** The catalog name for a result's evaluator id: the id itself for built-ins and unknown ids. */
    fun canonicalName(evaluatorId: String, known: Set<String> = customNames().toSet()): String {
        val candidate = DEPLOYED_SUFFIX.matchEntire(evaluatorId)?.groupValues?.get(1)
        return if (candidate != null && candidate in known) candidate else evaluatorId
    }

    /** Returns [results] re-keyed to catalog names. */
    fun canonicalise(results: List<EvaluationResult>): List<EvaluationResult> {
        val known = customNames().toSet()
        return results.map { it.copy(evaluatorId = canonicalName(it.evaluatorId, known)) }
    }
}
