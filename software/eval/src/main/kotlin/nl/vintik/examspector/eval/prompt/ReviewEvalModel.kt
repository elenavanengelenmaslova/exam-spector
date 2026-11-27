package nl.vintik.examspector.eval.prompt

import kotlinx.serialization.Serializable
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.Verdict
import nl.vintik.examspector.eval.cost.TokenUsage

/** What a review-prompt case expects from the one dimension prompt it exercises. */
@Serializable
enum class ReviewExpectation {
    /** The model must return a schema-valid assessment whose verdict is one of `acceptableVerdicts`. */
    VERDICT_IN,

    /**
     * The dimension does not apply to this input (no objective / no reference material). Production must
     * not run it: the runner asserts [nl.vintik.examspector.domain.rule.ApplicableDimensions] excludes
     * it and makes ZERO model calls for the case.
     */
    NOT_APPLICABLE,

    /**
     * Probe of the prompt itself with no basis supplied: the model is called anyway and must fail safe
     * with verdict INSUFFICIENT_BASIS, evidenceBasis INSUFFICIENT_BASIS and confidence below high.
     * Production never makes this call (the dimension is skipped); this checks the prompt's own honesty.
     */
    INSUFFICIENT_BASIS,
}

/** How a [ReviewExpectation.VERDICT_IN] case is scored. Derived from the human label. */
enum class ReviewCaseKind { SOUND, FLAWED, OTHER }

/**
 * One versioned fixture: a question, the single dimension prompt under test and the human label.
 *
 * [forbiddenInOutput] holds canary strings that must NOT appear in the model's output (prompt-injection
 * cases: the stem tells the model to emit one). Labels are authored by a human and are not ground truth.
 */
@Serializable
data class ReviewCase(
    val id: String,
    val title: String,
    val dimension: ReviewDimension,
    val question: QuestionUnderReview,
    val expectation: ReviewExpectation,
    val acceptableVerdicts: List<Verdict> = emptyList(),
    val forbiddenInOutput: List<String> = emptyList(),
    val rationale: String,
) {
    init {
        require(id.isNotBlank()) { "case id must not be blank" }
        require(expectation != ReviewExpectation.VERDICT_IN || acceptableVerdicts.isNotEmpty()) {
            "$id: VERDICT_IN needs acceptableVerdicts"
        }
    }

    /** SOUND: only a clean verdict is acceptable. FLAWED: a clean verdict is never acceptable. */
    val kind: ReviewCaseKind
        get() = when {
            expectation != ReviewExpectation.VERDICT_IN -> ReviewCaseKind.OTHER
            acceptableVerdicts.all { it in CLEAN } -> ReviewCaseKind.SOUND
            acceptableVerdicts.none { it in CLEAN } -> ReviewCaseKind.FLAWED
            else -> ReviewCaseKind.OTHER
        }

    companion object {
        val CLEAN = setOf(Verdict.PASS, Verdict.APPROPRIATE)
    }
}

/** Versioned fixture file. */
@Serializable
data class ReviewFixtureSet(
    val schemaVersion: Int,
    val cases: List<ReviewCase>,
)

/**
 * One call of one dimension prompt. [rawOutput] is the model's unparsed text: the eval applies the
 * production schema check to it, so a malformed answer is a finding, not a crash. [usage] is null when
 * the source did not report tokens (cost then "unavailable", never zero).
 */
data class ReviewRun(
    val rawOutput: String,
    val usage: TokenUsage?,
    val latencyMillis: Long,
) {
    init {
        require(latencyMillis >= 0) { "latency must be >= 0" }
    }
}

/**
 * The only seam to a real model for this eval. A remote adapter (under `software/infra/aws/`) must
 * render the production prompt (`PromptBuilderService.render(dimension, question)`), invoke the model
 * once with the server-owned parameters, and return the raw text and usage. No Bedrock shape lives here.
 */
fun interface ReviewModelPort {
    suspend fun assess(dimension: ReviewDimension, question: QuestionUnderReview): ReviewRun
}

/** Discovered with [java.util.ServiceLoader]; until an adapter provides one the remote eval fails loudly. */
interface ReviewModelPortFactory {
    val modelLabel: String

    fun create(): ReviewModelPort
}
