package nl.vintik.examspector.infra.aws.evalbedrock

import io.github.oshai.kotlinlogging.KotlinLogging
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralIssue
import nl.vintik.examspector.agent.domain.model.StructuralIssueCode
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.port.AiReviewPort
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.application.usecase.ReviewQuestionUseCase
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.ExamContext
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict
import nl.vintik.examspector.domain.rule.QuestionStructure
import nl.vintik.examspector.domain.rule.StructuralValidation
import nl.vintik.examspector.eval.cost.TokenUsage
import nl.vintik.examspector.eval.prompt.RevalidationModelPort
import nl.vintik.examspector.eval.prompt.RevalidationRun
import nl.vintik.examspector.infra.aws.core.config.ReviewTuning
import nl.vintik.examspector.infra.aws.review.PromptBuilderService
import nl.vintik.examspector.infra.aws.review.ReviewOutputChecker

private val logger = KotlinLogging.logger {}

/**
 * Revalidation eval seam. Mirrors `RevalidateCorrectedQuestionHandler` (agent-tools): trim the proposal, run the
 * inherited structure check, and only when it passes run the inherited [ReviewQuestionUseCase] over a Converse
 * backed [AiReviewPort]. `complete` has the same meaning as in production: structure valid, review ran, and no
 * dimension fell back to the fail-safe (INSUFFICIENT_BASIS with no confidence).
 *
 * This is a re-implementation of the handler's small mapping because agent-tools is a Lambda-packaged module
 * that the eval layer must not depend on; if the handler changes, change this too.
 */
internal class ConverseRevalidationModelPort(
    private val gateway: ConverseGateway,
    private val modelId: String,
    private val tuning: ReviewTuning,
    private val nanoClock: () -> Long = System::nanoTime,
) : RevalidationModelPort {

    override suspend fun revalidate(proposal: ProposedQuestion, examContext: ExamContext?): RevalidationRun {
        val started = nanoClock()
        val question = QuestionUnderReview(
            stem = proposal.stem.trim(),
            options = proposal.options.map { QuestionOption(it.id.trim(), it.text.trim(), it.isCorrect, it.explanation.trim()) },
            format = proposal.format,
            examContext = examContext,
        )
        val usage = UsageCollector()
        val result = when (val structure = QuestionStructure.validate(question)) {
            is StructuralValidation.Invalid -> RevalidationResult(StructuralOutcome.from(structure), review = null, complete = false)
            StructuralValidation.Valid -> {
                val port = ConverseAiReviewPort(gateway, modelId, tuning, usage)
                when (val outcome = ReviewQuestionUseCase(port).execute(question)) {
                    is ReviewOutcome.Reviewed -> RevalidationResult(StructuralOutcome.Valid, outcome.report, outcome.report.ranToTheEnd())
                    is ReviewOutcome.StructurallyRejected -> RevalidationResult(
                        StructuralOutcome.Invalid(
                            outcome.violations.map { StructuralIssue(StructuralIssueCode.valueOf(it.code.name), it.message) },
                        ),
                        review = null,
                        complete = false,
                    )
                }
            }
        }
        val elapsedMillis = ((nanoClock() - started) / 1_000_000L).coerceAtLeast(0)
        return RevalidationRun(result, usage.total(), elapsedMillis)
    }

    private fun ReviewReport.ranToTheEnd(): Boolean =
        assessments.isNotEmpty() && assessments.none { it.verdict == Verdict.INSUFFICIENT_BASIS && it.confidence == null }
}

/** Sums usage over the calls of one revalidation. Unreported usage on any call makes the total unavailable (null). */
internal class UsageCollector {
    private var input = 0L
    private var output = 0L
    private var cacheRead = 0L
    private var cacheKnown = true
    private var unreported = false

    @Synchronized
    fun add(usage: TokenUsage?) {
        if (usage == null) {
            unreported = true
            return
        }
        input += usage.inputTokens
        output += usage.outputTokens
        if (usage.cacheReadTokens == null) cacheKnown = false else cacheRead += usage.cacheReadTokens!!
    }

    /** Zero calls is a measured zero; any call without usage is unavailable. */
    @Synchronized
    fun total(): TokenUsage? = if (unreported) null else TokenUsage(input, output, if (cacheKnown) cacheRead else null)
}

/**
 * [AiReviewPort] over Converse for the revalidation eval: the production prompts, the production schema check and
 * the same bounded self-correction and fail-safe as `BedrockReviewAdapter`. A failed call or exhausted retries
 * yields the fail-safe INSUFFICIENT_BASIS (no confidence), which makes the revalidation incomplete, never a pass.
 */
internal class ConverseAiReviewPort(
    private val gateway: ConverseGateway,
    private val modelId: String,
    private val tuning: ReviewTuning,
    private val usage: UsageCollector,
) : AiReviewPort {
    private val promptBuilder = PromptBuilderService(tuning.maxReferenceEntries)
    private val checker = ReviewOutputChecker(tuning.maxOutputChars)

    override suspend fun assess(dimension: ReviewDimension, question: QuestionUnderReview): Assessment {
        var prompt = promptBuilder.render(dimension, question)
        if (prompt.system.length + prompt.user.length > tuning.maxInputChars) {
            logger.warn { "eval-bedrock revalidation dimension=$dimension outcome=input-cap" }
            return failSafe(dimension)
        }
        val base = prompt
        for (attempt in 0..tuning.maxRetries) {
            val call = ConverseCall(modelId, prompt.system, prompt.user, tuning.maxTokens, tuning.temperature)
            val completed = when (val outcome = gateway.converse(call)) {
                is ConverseOutcome.Completed -> outcome
                is ConverseOutcome.Failed -> return failSafe(dimension)
            }
            usage.add(completed.usage)
            when (val checked = checker.check(dimension, completed.text)) {
                is ReviewOutputChecker.Outcome.Valid -> return checked.assessment
                is ReviewOutputChecker.Outcome.Invalid -> {
                    logger.warn { "eval-bedrock revalidation dimension=$dimension outcome=schema-invalid attempt=${attempt + 1}" }
                    prompt = base.copy(
                        user = base.user + "\n\nYour previous response was rejected: ${checked.reason}\n" +
                            "Return a corrected response that satisfies the required output schema.",
                    )
                }
            }
        }
        return failSafe(dimension)
    }

    private fun failSafe(dimension: ReviewDimension) = Assessment(
        dimension = dimension,
        verdict = Verdict.INSUFFICIENT_BASIS,
        explanation = "The review could not be completed.",
        evidenceBasis = EvidenceBasis.INSUFFICIENT_BASIS,
        confidence = null,
    )
}
