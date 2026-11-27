package nl.vintik.examspector.infra.aws.agentevaluators.evaluator

import kotlinx.serialization.json.JsonElement
import nl.vintik.examspector.infra.aws.agentevaluators.span.ObservedSession

/** Evaluation level a code-based evaluator is registered at. */
enum class EvaluationLevel { SESSION, TRACE, TOOL_CALL }

/** Which traces/spans the service asks to score. Absent (null) at SESSION level. */
data class EvaluationTarget(val traceIds: List<String>, val spanIds: List<String>)

/**
 * Everything an evaluator may look at. [session] is always the full session; [targetSession] is the
 * session limited to the target traces (equal to [session] when there is no trace target).
 * [referenceInputs] is ground truth, passed through untouched.
 */
data class EvaluationContext(
    val level: EvaluationLevel,
    val session: ObservedSession,
    val target: EvaluationTarget?,
    val referenceInputs: List<JsonElement>,
) {
    val targetSession: ObservedSession =
        target?.traceIds?.takeIf { it.isNotEmpty() }?.let(session::inTraces) ?: session
}

/**
 * Result of one evaluation. Maps 1:1 onto the AgentCore response contract: [Scored] is
 * `{label, value, explanation}`, [Errored] is `{errorCode, errorMessage}`.
 *
 * Explanations and error messages must be content-free: tool names, counts and statuses only, never
 * question text, tool arguments or tool results.
 */
sealed interface EvaluationResult {
    data class Scored(val label: String, val value: Double?, val explanation: String?) : EvaluationResult
    data class Errored(val errorCode: String, val errorMessage: String) : EvaluationResult

    companion object {
        const val PASS = "PASS"
        const val FAIL = "FAIL"

        fun pass(explanation: String) = Scored(PASS, 1.0, explanation)
        fun fail(explanation: String) = Scored(FAIL, 0.0, explanation)
        fun error(code: String, message: String) = Errored(code, message)
    }
}

/**
 * One deterministic assertion over a session. Implementations are pure Kotlin: no AWS types, no I/O,
 * no clock, no randomness, no model. Add a new one by implementing this and subclassing
 * `EvaluatorLambda` (see the `lambda` package).
 */
interface CodeEvaluator {
    /** Stable name, used in logs only (never in a result). */
    val name: String

    /** Levels this evaluator can score; a request at any other level yields `UNSUPPORTED_LEVEL`. */
    val supportedLevels: Set<EvaluationLevel>

    fun evaluate(context: EvaluationContext): EvaluationResult
}
