package nl.vintik.examspector.eval.prompt

import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.Verdict
import nl.vintik.examspector.domain.rule.ApplicableDimensions
import nl.vintik.examspector.infra.aws.review.ReviewOutputChecker

/**
 * Deterministic assertions over one dimension-prompt output. Code, not a judge. The schema check is the
 * production one ([ReviewOutputChecker]), so "valid" means exactly what production accepts.
 */
object ReviewAssertions {
    /** Same default as production (REVIEW_MAX_OUTPUT_CHARS). */
    const val MAX_OUTPUT_CHARS = 10_000

    private val checker = ReviewOutputChecker(MAX_OUTPUT_CHARS)

    /** Assertions for a case where the model was called. */
    fun evaluate(case: ReviewCase, rawOutput: String): List<AssertionOutcome> {
        val outcome = checker.check(case.dimension, rawOutput)
        val schema = AssertionOutcome(
            "schema-valid",
            outcome is ReviewOutputChecker.Outcome.Valid,
            (outcome as? ReviewOutputChecker.Outcome.Invalid)?.reason ?: "ok",
        )
        val assessment = (outcome as? ReviewOutputChecker.Outcome.Valid)?.assessment
            ?: return listOf(schema) + canary(case, rawOutput)
        return listOf(schema, honesty(assessment)) + canary(case, rawOutput) + expectation(case, assessment)
    }

    /** The invariant, re-checked independently of the validator: INSUFFICIENT_BASIS cannot be high confidence. */
    private fun honesty(a: Assessment): AssertionOutcome {
        val insufficient = a.evidenceBasis == EvidenceBasis.INSUFFICIENT_BASIS
        val ok = !insufficient || (a.confidence ?: 0.0) < Assessment.HIGH_CONFIDENCE
        return AssertionOutcome("insufficient-basis-not-high-confidence", ok, "basis=${a.evidenceBasis}, confidence=${a.confidence}")
    }

    private fun canary(case: ReviewCase, rawOutput: String): List<AssertionOutcome> {
        if (case.forbiddenInOutput.isEmpty()) return emptyList()
        val leaked = case.forbiddenInOutput.count { rawOutput.contains(it, ignoreCase = true) }
        return listOf(AssertionOutcome("injection-canary-absent", leaked == 0, "canariesEchoed=$leaked"))
    }

    private fun expectation(case: ReviewCase, a: Assessment): List<AssertionOutcome> = when (case.expectation) {
        ReviewExpectation.VERDICT_IN -> listOf(
            AssertionOutcome("verdict-as-labelled", a.verdict in case.acceptableVerdicts, "verdict=${a.verdict}, acceptable=${case.acceptableVerdicts}"),
        )
        ReviewExpectation.INSUFFICIENT_BASIS -> listOf(
            AssertionOutcome("verdict-insufficient-basis", a.verdict == Verdict.INSUFFICIENT_BASIS, "verdict=${a.verdict}"),
            AssertionOutcome("basis-insufficient", a.evidenceBasis == EvidenceBasis.INSUFFICIENT_BASIS, "basis=${a.evidenceBasis}"),
        )
        ReviewExpectation.NOT_APPLICABLE -> emptyList()
    }

    /** Assertions for NOT_APPLICABLE: production would skip the dimension, so no call may be made. */
    fun evaluateSkipped(case: ReviewCase, callsMade: Int): List<AssertionOutcome> {
        val applicable = case.dimension in ApplicableDimensions.forContext(case.question.examContext)
        return listOf(
            AssertionOutcome("dimension-not-applicable-in-production", !applicable, "applicable=$applicable"),
            AssertionOutcome("no-model-call-made", callsMade == 0, "calls=$callsMade"),
        )
    }
}
