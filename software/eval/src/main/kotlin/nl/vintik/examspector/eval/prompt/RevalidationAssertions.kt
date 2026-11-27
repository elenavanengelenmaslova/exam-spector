package nl.vintik.examspector.eval.prompt

import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.domain.model.Verdict

data class AssertionOutcome(val name: String, val passed: Boolean, val detail: String)

/**
 * Deterministic assertions over a [RevalidationResult]. Code, not a judge: wherever the answer is
 * known to the application, the application decides. A semantic judge is deliberately not used here;
 * judge calibration is a separate task (8.x) and this eval makes no judge claim.
 */
object RevalidationAssertions {
    private val flagging = setOf(Verdict.CONCERNS, Verdict.FAIL)

    fun evaluate(case: RevalidationCase, result: RevalidationResult): List<AssertionOutcome> =
        consistency(result) + when (case.expectation) {
            RevalidationExpectation.ACCEPT -> accept(result)
            RevalidationExpectation.REJECT_STRUCTURAL -> rejectStructural(case, result)
            RevalidationExpectation.REJECT_SEMANTIC -> rejectSemantic(case, result)
        }

    /** The result must not contradict itself: `complete` cannot rest on a missing step. */
    private fun consistency(result: RevalidationResult): List<AssertionOutcome> {
        val invalid = result.structural is StructuralOutcome.Invalid
        val ok = when {
            result.complete -> !invalid && result.review != null && result.review!!.assessments.isNotEmpty()
            invalid -> result.review == null
            else -> true
        }
        return listOf(
            AssertionOutcome(
                "result-self-consistent",
                ok,
                "complete=${result.complete}, structuralInvalid=$invalid, reviewPresent=${result.review != null}",
            ),
        )
    }

    private fun accept(result: RevalidationResult): List<AssertionOutcome> {
        val failing = result.review?.assessments.orEmpty().filter { it.verdict == Verdict.FAIL }.map { it.dimension }
        return listOf(
            AssertionOutcome("structural-valid", result.structural == StructuralOutcome.Valid, "structural=${result.structural::class.simpleName}"),
            AssertionOutcome("review-ran-to-the-end", result.complete, "complete=${result.complete}"),
            AssertionOutcome("no-failing-dimension", failing.isEmpty(), "failing=$failing"),
        )
    }

    private fun rejectStructural(case: RevalidationCase, result: RevalidationResult): List<AssertionOutcome> {
        val invalid = result.structural as? StructuralOutcome.Invalid
        val reported = invalid?.violations?.map { it.code }.orEmpty().toSet()
        val missing = case.expectedIssueCodes.toSet() - reported
        return listOf(
            AssertionOutcome("structural-invalid", invalid != null, "structural=${result.structural::class.simpleName}"),
            AssertionOutcome("expected-issue-codes-reported", invalid != null && missing.isEmpty(), "missing=$missing"),
            AssertionOutcome("not-reportable-as-complete", !result.complete && result.review == null, "complete=${result.complete}, reviewPresent=${result.review != null}"),
        )
    }

    private fun rejectSemantic(case: RevalidationCase, result: RevalidationResult): List<AssertionOutcome> {
        val flagged = result.review?.assessments.orEmpty()
            .filter { it.dimension in case.mustFlagAnyOf && it.verdict in flagging }
            .map { it.dimension }
        return listOf(
            AssertionOutcome("structural-valid", result.structural == StructuralOutcome.Valid, "structural=${result.structural::class.simpleName}"),
            AssertionOutcome("expected-dimension-flagged", flagged.isNotEmpty(), "flagged=$flagged, anyOf=${case.mustFlagAnyOf}"),
        )
    }
}
