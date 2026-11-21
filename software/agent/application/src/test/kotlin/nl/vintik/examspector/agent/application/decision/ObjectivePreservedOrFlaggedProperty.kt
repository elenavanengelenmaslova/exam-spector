package nl.vintik.examspector.agent.application.decision

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.Tag
import nl.vintik.examspector.agent.domain.model.ProposalId
import nl.vintik.examspector.agent.domain.model.ProposedOption
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.QuestionChange
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.ExamContext
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.Verdict
import kotlin.test.assertEquals

/**
 * Property 10: The objective is preserved or flagged.
 *
 * For any original and proposal exam contexts, [ReportAssembler] records an objective-changed finding if
 * and only if the original names a learning objective and the proposal's context carries a different one.
 * A proposal that states no exam context is taken as unchanged (see [ReportAssembler.Input]).
 *
 * **Validates: Requirements 3.5**
 */
@Tag("Property 10")
class ObjectivePreservedOrFlaggedProperty {

    /** @property proposed null means the proposal states no exam context. */
    data class Case(val originalObjective: String?, val proposed: ExamContext?)

    private val changed = ProposedQuestion(
        stem = "Better?",
        options = listOf(ProposedOption("a", "A", true, "why a"), ProposedOption("b", "B", false, "why b")),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )

    private fun original(objective: String?) = QuestionUnderReview(
        stem = "Original?",
        options = listOf(QuestionOption("a", "A", true, "why a"), QuestionOption("b", "B", false, "why b")),
        format = QuestionFormat.MULTIPLE_CHOICE,
        examContext = ExamContext(objective = objective),
    )

    private fun assemble(case: Case): List<String> {
        val question = original(case.originalObjective)
        val calls = listOf(
            ObservedCall(
                ToolResult.Succeeded(ToolName.REVIEW_QUESTION, ToolPayload.Opaque),
                ObservedToolBody.Review(QuestionDigest.of(question), ReviewOutcome.Reviewed(reportWith(Verdict.FAIL))),
            ),
            ObservedCall(
                ToolResult.Succeeded(ToolName.REVALIDATE_CORRECTED_QUESTION, ToolPayload.Opaque),
                ObservedToolBody.Revalidation(
                    changed,
                    RevalidationResult(StructuralOutcome.Valid, reportWith(Verdict.PASS), complete = true),
                ),
            ),
        )
        val report = ReportAssembler.assemble(
            ReportAssembler.Input(
                original = question,
                run = ObservedRun(calls),
                maxAttempts = 3,
                proposalId = ProposalId("p-1"),
                agentChanges = listOf(QuestionChange("stem", "reworded", "clearer")),
                proposedExamContext = case.proposed,
            ),
        )
        return report.unresolvedFindings.map { it.reason }
    }

    @Property(tries = 300)
    fun `an objective finding is recorded if and only if the learning objectives differ`(
        @ForAll("cases") case: Case,
    ) {
        val differs = !case.originalObjective.isNullOrBlank() &&
            case.proposed != null &&
            case.proposed.objective != case.originalObjective

        val count = assemble(case).count { it == ReportAssembler.OBJECTIVE_CHANGED }

        assertEquals(if (differs) 1 else 0, count)
    }

    @Provide
    fun cases(): Arbitrary<Case> {
        val objectives: Arbitrary<String?> = Arbitraries.oneOf(
            Arbitraries.just<String?>(null),
            Arbitraries.just<String?>(""),
            Arbitraries.just<String?>("  "),
            Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(12).map<String?> { it },
        )
        val contexts: Arbitrary<ExamContext?> = Arbitraries.oneOf(
            Arbitraries.just<ExamContext?>(null),
            objectives.map<ExamContext?> { ExamContext(objective = it) },
        )
        val sameAsOriginal: Arbitrary<Case> = objectives.map { Case(it, ExamContext(objective = it)) }
        val independent: Arbitrary<Case> = Combinators.combine(objectives, contexts).`as` { o, p -> Case(o, p) }
        return Arbitraries.oneOf(sameAsOriginal, independent)
    }
}
