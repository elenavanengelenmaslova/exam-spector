package nl.vintik.examspector.eval.pillar

/** The six evaluation pillars (docs/testing.md). Policy compliance is deliberately NOT one of them. */
enum class Pillar(val code: String, val question: String) {
    P1_TASK_COMPLETION("P1", "Does the agent achieve its intended goal?"),
    P2_TOOL_SELECTION_AND_ARGUMENTS("P2", "Right tools, valid arguments?"),
    P3_TRAJECTORY("P3", "Expected steps and decisions?"),
    P4_EFFICIENCY("P4", "Time, computation, cost?"),
    P5_OUTPUT_CORRECTNESS("P5", "Accurate, relevant, consistent?"),
    P6_MODEL_COMPARISON("P6", "Comparable quality more efficiently?"),
}

/** AgentCore Evaluations evaluation level (CreateEvaluator: TOOL_CALL, TRACE or SESSION). */
enum class PillarEvaluationLevel { SESSION, TRACE, TOOL_CALL }

/** Where an evaluator comes from. */
enum class PillarEvaluatorKind { BUILT_IN, CUSTOM_CODE }

/**
 * How an evaluator's result is reported. Policy compliance is a separate category: it gates a scenario
 * but never contributes to any pillar score.
 */
sealed interface PillarClassification {
    /** Contributes to the score of each listed pillar (never empty). */
    data class Scored(val pillars: Set<Pillar>) : PillarClassification {
        init {
            require(pillars.isNotEmpty()) { "A scored evaluator must map to at least one pillar" }
        }
    }

    /** Reported separately from all six pillars; a hard gate, not a score. */
    data object PolicyCompliance : PillarClassification
}
