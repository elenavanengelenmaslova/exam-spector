package nl.vintik.examspector.infra.aws.agenttools.tool

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.agent.domain.model.EvidenceCitation
import nl.vintik.examspector.agent.domain.model.Finding
import nl.vintik.examspector.agent.domain.model.ProposedOption
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.QuestionChange
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralIssue
import nl.vintik.examspector.agent.domain.model.StructuralIssueCode
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.application.usecase.ReviewQuestionUseCase
import nl.vintik.examspector.domain.model.ExamContext
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict
import nl.vintik.examspector.domain.rule.QuestionStructure
import nl.vintik.examspector.domain.rule.StructuralValidation

/**
 * Tool input: the complete [ProposedQuestion] and an optional [ExamContext], plus the agent's own
 * [changes], [citations] and [agentFindings]. Those three are untrusted claims: the tool validates their
 * shape on decoding and otherwise never lets them influence the revalidation. The Runner reads them from
 * the observed call and filters them (ledger, bounds). There is deliberately no `revalidation` field, so
 * an agent-supplied result is dropped by decoding (Req 5.2).
 *
 * The proposal's own invariants (stem, at least two options, an explanation for every option) run on
 * decoding, so an incomplete proposal is `INVALID_ARGUMENTS` before any model call (Req 3.1, 3.2).
 */
@Serializable
data class RevalidateCorrectedQuestionInput(
    val question: ProposedQuestion,
    val examContext: ExamContext? = null,
    val changes: List<QuestionChange> = emptyList(),
    val citations: List<EvidenceCitation> = emptyList(),
    val agentFindings: List<Finding> = emptyList(),
)

/**
 * The normalised [proposal] and the [revalidation] this tool computed itself (Req 5.1). The agent's
 * changes, citations and findings are not echoed: they are not tool output and carry no authority.
 */
@Serializable
data class RevalidateCorrectedQuestionOutput(
    val proposal: ProposedQuestion,
    val revalidation: RevalidationResult,
)

/**
 * `revalidate_corrected_question`: converts the proposal to the inherited [QuestionUnderReview], runs the
 * inherited [QuestionStructure] and, only when that passes, the inherited [ReviewQuestionUseCase], both
 * unchanged. Returns a [RevalidationResult] (Req 5.5).
 *
 * `complete` is true only when the structure is valid AND the review ran AND no dimension fell back to
 * the review adapter's fail-safe. That fail-safe is an `INSUFFICIENT_BASIS` verdict with no confidence
 * (kill switch, input cap, Bedrock error, retries exhausted); a model-reported insufficient basis
 * carries a confidence and is a content reason, so it does not make the revalidation incomplete.
 * `RevalidationGate` rejects any incomplete result.
 *
 * Question content goes back to the caller only through the report; it is never logged.
 */
class RevalidateCorrectedQuestionHandler(
    private val reviewQuestion: ReviewQuestionUseCase,
) : ToolHandler<RevalidateCorrectedQuestionInput, RevalidateCorrectedQuestionOutput>(
    toolName = ToolName.REVALIDATE_CORRECTED_QUESTION,
    input = RevalidateCorrectedQuestionInput.serializer(),
    output = RevalidateCorrectedQuestionOutput.serializer(),
) {
    override fun execute(args: RevalidateCorrectedQuestionInput): ToolResponse<RevalidateCorrectedQuestionOutput> {
        val proposal = normalised(args.question)
        val question = QuestionUnderReview(
            stem = proposal.stem,
            options = proposal.options.map { QuestionOption(it.id, it.text, it.isCorrect, it.explanation) },
            format = proposal.format,
            examContext = args.examContext,
        )
        val structure = QuestionStructure.validate(question)
        if (structure is StructuralValidation.Invalid) {
            return ToolResponse.Succeeded(RevalidateCorrectedQuestionOutput(proposal, rejected(structure)))
        }
        val result = when (val outcome = runBlocking { reviewQuestion.execute(question) }) {
            is ReviewOutcome.Reviewed -> RevalidationResult(
                structural = StructuralOutcome.Valid,
                review = outcome.report,
                complete = outcome.report.ranToTheEnd(),
            )
            // The use case disagreeing with the structure check is never a pass.
            is ReviewOutcome.StructurallyRejected -> RevalidationResult(
                structural = StructuralOutcome.Invalid(
                    outcome.violations.map { StructuralIssue(StructuralIssueCode.valueOf(it.code.name), it.message) },
                ),
                review = null,
                complete = false,
            )
        }
        return ToolResponse.Succeeded(RevalidateCorrectedQuestionOutput(proposal, result))
    }

    /** Trims every text field, so the proposal the Runner compares and stores has one canonical shape. */
    private fun normalised(question: ProposedQuestion) = ProposedQuestion(
        stem = question.stem.trim(),
        options = question.options.map {
            ProposedOption(it.id.trim(), it.text.trim(), it.isCorrect, it.explanation.trim())
        },
        format = question.format,
    )

    private fun rejected(invalid: StructuralValidation.Invalid) = RevalidationResult(
        structural = StructuralOutcome.from(invalid),
        review = null,
        complete = false,
    )

    private fun ReviewReport.ranToTheEnd(): Boolean =
        assessments.isNotEmpty() &&
            assessments.none { it.verdict == Verdict.INSUFFICIENT_BASIS && it.confidence == null }
}
