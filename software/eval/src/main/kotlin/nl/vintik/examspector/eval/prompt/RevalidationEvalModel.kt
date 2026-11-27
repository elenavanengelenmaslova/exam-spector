package nl.vintik.examspector.eval.prompt

import kotlinx.serialization.Serializable
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralIssueCode
import nl.vintik.examspector.domain.model.ExamContext
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.eval.cost.TokenUsage

/**
 * What a revalidation case expects. The outcome is about the *revalidation result*, not about how the
 * agent got to the proposal.
 */
@Serializable
enum class RevalidationExpectation {
    /** A sound correction: structurally valid, review ran to the end, no dimension FAILs. */
    ACCEPT,

    /** A structurally broken proposal: rejected by the deterministic structure check, no review. */
    REJECT_STRUCTURAL,

    /** A structurally valid but still-flawed proposal: at least one named dimension must be flagged. */
    REJECT_SEMANTIC,
}

/**
 * One versioned fixture: a complete [proposal] to revalidate and what the revalidation must say.
 *
 * [expectedIssueCodes] is used by REJECT_STRUCTURAL; [mustFlagAnyOf] by REJECT_SEMANTIC (at least one of
 * these dimensions must come back CONCERNS or FAIL). Neither is a model-verified ground truth: the human
 * author labelled them, and `docs/testing.md` says so.
 */
@Serializable
data class RevalidationCase(
    val id: String,
    val title: String,
    val expectation: RevalidationExpectation,
    val proposal: ProposedQuestion,
    val examContext: ExamContext? = null,
    val expectedIssueCodes: List<StructuralIssueCode> = emptyList(),
    val mustFlagAnyOf: List<ReviewDimension> = emptyList(),
    val rationale: String,
) {
    init {
        require(id.isNotBlank()) { "case id must not be blank" }
        require(expectation != RevalidationExpectation.REJECT_STRUCTURAL || expectedIssueCodes.isNotEmpty()) {
            "$id: REJECT_STRUCTURAL needs expectedIssueCodes"
        }
        require(expectation != RevalidationExpectation.REJECT_SEMANTIC || mustFlagAnyOf.isNotEmpty()) {
            "$id: REJECT_SEMANTIC needs mustFlagAnyOf"
        }
    }
}

/** Versioned fixture file. */
@Serializable
data class RevalidationFixtureSet(
    val schemaVersion: Int,
    val cases: List<RevalidationCase>,
)

/**
 * One revalidation of one proposal, as returned by the port.
 *
 * [usage] is null when the model source did not report token counts; that is then "unavailable" in
 * the cost report, never zero. [latencyMillis] is the wall-clock time the adapter measured around the call.
 */
data class RevalidationRun(
    val result: RevalidationResult,
    val usage: TokenUsage?,
    val latencyMillis: Long,
) {
    init {
        require(latencyMillis >= 0) { "latency must be >= 0" }
    }
}

/**
 * The only seam to a real model for this eval. A remote adapter (under `software/infra/aws/`, where
 * AWS SDK use is allowed) must run the *same* revalidation path production uses (structure check, then
 * the inherited review prompts) and report usage. Local tests use a fake. No Bedrock API shape lives here.
 */
fun interface RevalidationModelPort {
    suspend fun revalidate(proposal: ProposedQuestion, examContext: ExamContext?): RevalidationRun
}

/**
 * Discovered with [java.util.ServiceLoader] by the remote eval, so the eval module needs no AWS SDK.
 * Until an adapter module provides one, the remote eval fails loudly rather than passing vacuously.
 */
interface RevalidationModelPortFactory {
    /** Human-readable model/adapter label recorded in the report (e.g. the model id). */
    val modelLabel: String

    fun create(): RevalidationModelPort
}
