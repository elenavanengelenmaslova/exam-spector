package nl.vintik.examspector.agent.application.decision

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.examspector.agent.domain.model.RepairVerdict
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.Verdict
import kotlin.test.assertNotEquals

class FinalVerdictPolicyProperty {
    private val success: Arbitrary<ToolResult> =
        Arbitraries.of(*ToolName.entries.toTypedArray()).map { ToolResult.Succeeded(it, ToolPayload.Opaque) }
    private val bad: Arbitrary<ToolResult> = Arbitraries.oneOf(
        Arbitraries.of(*ToolName.entries.toTypedArray())
            .flatMap { t -> Arbitraries.of(*FailureReason.entries.toTypedArray()).map { ToolResult.Failed(t, it) as ToolResult } },
        Arbitraries.of(*ToolName.entries.toTypedArray()).map { ToolResult.Denied(it) as ToolResult },
    )

    @Provide
    fun inputsWithFailure(): Arbitrary<VerdictInput> {
        val tools = Combinators.combine(success.list().ofMaxSize(5), bad, success.list().ofMaxSize(5))
            .`as` { a, b, c -> a + b + c }
        val review: Arbitrary<ReviewOutcome?> = Arbitraries.of(
            null,
            ReviewOutcome.StructurallyRejected(emptyList()),
            ReviewOutcome.Reviewed(reportWith(Verdict.PASS)),
            ReviewOutcome.Reviewed(reportWith(Verdict.FAIL)),
        )
        val proposal = Arbitraries.of(true, false).map { present ->
            if (present) {
                sampleProposal(emptyList()).copy(
                    revalidation = RevalidationResult(StructuralOutcome.Valid, reportWith(Verdict.PASS), complete = true),
                )
            } else {
                null
            }
        }
        return Combinators.combine(tools, review, proposal)
            .`as` { t, r, p -> verdictInput(t, r, p) }
    }

    /**
     * Property 2: A tool failure never yields REPAIRED.
     * **Validates: Requirements 5.3**
     */
    @Property(tries = 200)
    fun `any failed or denied tool result never yields REPAIRED`(@ForAll("inputsWithFailure") input: VerdictInput) {
        assertNotEquals(RepairVerdict.REPAIRED, FinalVerdictPolicy.decide(input).verdict)
    }
}
