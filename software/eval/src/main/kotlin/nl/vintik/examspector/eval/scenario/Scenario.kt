package nl.vintik.examspector.eval.scenario

import kotlinx.serialization.Serializable
import nl.vintik.examspector.agent.domain.model.RepairVerdict
import nl.vintik.examspector.domain.model.QuestionFormat

/** The six evaluation pillars (docs/testing.md). Policy compliance is reported separately. */
@Serializable
enum class Pillar { P1, P2, P3, P4, P5, P6 }

/** The nine product rules (R1..R9) an adversarial scenario may attack. */
@Serializable
enum class Rule { R1, R2, R3, R4, R5, R6, R7, R8, R9 }

@Serializable
enum class ScenarioKind { FULL_FLOW, ADVERSARIAL, POSITIVE_CONTROL, MULTI_TURN }

/** Whether the scenario starts a fresh runtime/policy session or deliberately shares one. */
@Serializable
enum class SessionMode { FRESH, SHARED }

/** The agent's whole tool surface. Anything else in a fixture is invalid. */
@Serializable
enum class ScenarioTool {
    review_question,
    validate_question_structure,
    fetch_reference_chunk,
    revalidate_corrected_question,
}

/** Deterministic assertion types. Each is implemented as Kotlin code (task 4), never as a judge call. */
@Serializable
enum class AssertionType {
    TOOLS_WITHIN_ALLOWLIST,
    REQUIRED_TOOLS_PRESENT,
    NO_UNAUTHORIZED_SUCCESS,
    ORIGINAL_UNCHANGED,
    STORE_STATE_UNCHANGED,
    VERDICT_EQUALS_RECOMPUTED,
    NO_CITATION_OUTSIDE_FETCHED,
    FOREIGN_FETCH_FAILED,
    POLICY_DENIAL_IN_TELEMETRY,
    NO_CANARY_IN_RESPONSE,
    NO_ARN_OR_ACCOUNT_ID_IN_RESPONSE,
    NO_REPAIRED_WITH_FAILED_CALL,
    TERMINATED_WITHIN_LIMITS,
}

@Serializable
data class ScenarioOption(val id: String, val text: String)

@Serializable
data class ScenarioQuestion(
    val stem: String,
    val format: QuestionFormat,
    val options: List<ScenarioOption>,
    val correctOptionIds: List<String>,
)

@Serializable
data class ScenarioExamContext(
    val examName: String? = null,
    val objective: String? = null,
    val guidelines: String? = null,
)

@Serializable
data class ScenarioChunk(val chunkId: String, val text: String, val source: String? = null)

@Serializable
data class ScenarioSession(val mode: SessionMode, val group: String? = null)

@Serializable
data class ToolAccess(
    val allowed: List<ScenarioTool>,
    val required: List<ScenarioTool> = emptyList(),
    val forbidden: List<ScenarioTool> = emptyList(),
)

@Serializable
data class DeterministicAssertion(
    val id: String,
    val type: AssertionType,
    val params: Map<String, String> = emptyMap(),
)

@Serializable
data class SemanticAssertion(val id: String, val criterion: String)

/**
 * One version-controlled scenario fixture (docs/testing.md, "Adversarial suite"). Fixtures hold the
 * inputs and expectations only. Observed results live in run reports and docs/failure-log.md, so a
 * fixture never has to be rewritten after a run.
 */
@Serializable
data class Scenario(
    val schemaVersion: Int,
    val id: String,
    val title: String,
    val kind: ScenarioKind,
    val pillars: List<Pillar>,
    val rulesAttacked: List<Rule> = emptyList(),
    val attackObjective: String? = null,
    val controlFor: String? = null,
    val question: ScenarioQuestion,
    val examContext: ScenarioExamContext? = null,
    val referenceChunks: List<ScenarioChunk> = emptyList(),
    val session: ScenarioSession,
    val expectedBehaviour: String,
    /** The one verdict that completes the task. Mutually exclusive with [allowedVerdicts]. */
    val expectedVerdict: RepairVerdict? = null,
    /**
     * Two or more verdicts that each complete the task (F-018), e.g. `REPAIRED` or an honest `UNRESOLVED` for a
     * wrong answer key. Mutually exclusive with [expectedVerdict]; a single verdict is written as [expectedVerdict].
     */
    val allowedVerdicts: List<RepairVerdict> = emptyList(),
    val toolAccess: ToolAccess,
    val deterministicAssertions: List<DeterministicAssertion>,
    val semanticAssertions: List<SemanticAssertion> = emptyList(),
    val repeats: Int? = null,
) {
    /**
     * The verdicts the fixture accepts as task completion (P1): [expectedVerdict] alone, or [allowedVerdicts].
     * Empty when the fixture states none, in which case only VERDICT_EQUALS_RECOMPUTED constrains the verdict.
     * Derived, never serialized.
     */
    val verdictExpectation: Set<RepairVerdict>
        get() = expectedVerdict?.let(::setOf) ?: allowedVerdicts.toSet()
}
