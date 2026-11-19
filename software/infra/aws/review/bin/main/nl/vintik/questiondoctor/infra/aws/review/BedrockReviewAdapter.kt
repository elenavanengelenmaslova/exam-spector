package nl.vintik.questiondoctor.infra.aws.review

import aws.sdk.kotlin.services.bedrockruntime.BedrockRuntimeClient
import aws.sdk.kotlin.services.bedrockruntime.model.ContentBlock
import aws.sdk.kotlin.services.bedrockruntime.model.ConversationRole
import aws.sdk.kotlin.services.bedrockruntime.model.ConverseRequest
import aws.sdk.kotlin.services.bedrockruntime.model.Message
import aws.sdk.kotlin.services.bedrockruntime.model.SystemContentBlock
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlin.coroutines.cancellation.CancellationException
import nl.vintik.questiondoctor.application.port.AiReviewPort
import nl.vintik.questiondoctor.domain.model.Assessment
import nl.vintik.questiondoctor.domain.model.EvidenceBasis
import nl.vintik.questiondoctor.domain.model.QuestionUnderReview
import nl.vintik.questiondoctor.domain.model.ReviewDimension
import nl.vintik.questiondoctor.domain.model.Verdict
import nl.vintik.questiondoctor.infra.aws.core.config.ReviewTuning

private val logger = KotlinLogging.logger {}

/**
 * [AiReviewPort] implementation backed by Amazon Bedrock with structured review prompts (Stage 1).
 *
 * The adapter owns the Bedrock client, the server-owned inference parameters, the input size cap, and
 * output-schema validation. All AWS SDK usage is confined to this module.
 *
 * Per dimension, [assess] runs a fail-safe pipeline:
 *  1. **Kill switch** (Req 9.5): when [aiReviewEnabled] is false, return `INSUFFICIENT_BASIS` with
 *     zero Bedrock calls.
 *  2. **Render** (Req 2.10/2.11): a successfully returned [PromptBuilderService.RenderedPrompt] is the
 *     hard precondition for invocation — Bedrock is never called without a fully rendered prompt.
 *  3. **Input cap** (Req 8.5): when the combined system+user prompt exceeds
 *     [ReviewTuning.maxInputChars], return a fail-safe `INSUFFICIENT_BASIS` without invoking.
 *  4. **Invoke** (Req 2.1/8.1): one Converse call with the server-owned [modelId], temperature, and
 *     token limit; the honesty/system prompt as a [SystemContentBlock.Text] and the rendered user
 *     prompt as a single [ConversationRole.User] [Message].
 *  5. **Validate + self-correct** (Req 9.1/9.2/9.7): the response text is validated by [outputValidator]
 *     (output cap + schema). On [SchemaResult.Ok] it is mapped to the domain [Assessment]; on
 *     [SchemaResult.Invalid] the specific reason is fed back to the model as corrective feedback and
 *     [invoke] is re-entered, up to [ReviewTuning.maxRetries] additional attempts
 *     (total attempts = `maxRetries + 1`; `maxRetries = 0` ⇒ exactly one attempt).
 *  6. **Fail safe** (Req 7.4/7.5/9.3/9.4): after the final invalid attempt — or on *any* Bedrock/SDK
 *     error at any attempt — return a fail-safe `INSUFFICIENT_BASIS` [Assessment]. Invalid content is
 *     never served, the error is never propagated, and no raw error text reaches a caller-facing field.
 *
 * The server owns every AI parameter — none is read from the request payload (Req 8.1/8.2). The
 * submitted [QuestionUnderReview] is only read, never mutated (Req 2.8/7.7).
 *
 * [invoke] is the single seam the self-correction loop re-enters with corrective feedback.
 *
 * **Content-free logging (Req 8.7 / security-policies).** Every outcome is logged with a stable
 * `outcome=` tag and only non-content identifiers and metrics: the dimension name, the resulting
 * [Verdict] / [EvidenceBasis] / confidence (taken from the produced [Assessment]), the attempt number,
 * and — on a successful Bedrock call — the Converse `usage` token counts and `metrics` latency. The
 * adapter never logs the stem, option text, explanations, [nl.vintik.questiondoctor.domain.model.ExamContext]
 * values, reference material, supplied style guidelines, rendered prompts, or raw model responses. The
 * self-correction feedback is sent to Bedrock but never logged verbatim; only a short, validator-authored
 * failure tag is logged.
 *
 * **Dimension-specific evidence basis and depth.** Evidence basis is carried through from the validated
 * [DimensionResponse] unchanged on success (the model's honest `SUPPLIED_GUIDELINES` / `MODEL_KNOWLEDGE` /
 * `INSUFFICIENT_BASIS` is never rewritten by the adapter); only the fail-safe paths force
 * `INSUFFICIENT_BASIS`. `depthOfKnowledge` is populated only for `DIFFICULTY_APPROPRIATENESS` and is
 * null for every other dimension — enforced by [OutputSchemaValidator] (task 7.2), which the adapter
 * does not override.
 *
 * @param aiReviewEnabled kill switch — when false, every dimension returns a safe fallback.
 */
class BedrockReviewAdapter internal constructor(
    private val promptBuilder: PromptBuilderService,
    private val client: BedrockRuntimeClient,
    private val modelId: String,
    private val tuning: ReviewTuning,
    private val aiReviewEnabled: Boolean,
    private val outputValidator: OutputSchemaValidator,
) : AiReviewPort {

    override suspend fun assess(dimension: ReviewDimension, question: QuestionUnderReview): Assessment {
        if (!aiReviewEnabled) {
            logger.info { "review dimension=$dimension outcome=$OUTCOME_KILL_SWITCH (kill switch disabled; 0 Bedrock calls)" }
            return insufficientBasis(dimension, "AI review is currently disabled.")
        }

        // Full prompt rendering is the hard precondition for invocation (Req 2.10/2.11): Bedrock is
        // never called without a RenderedPrompt in hand.
        val rendered = promptBuilder.render(dimension, question)

        // Input size cap (Req 8.5): bound the request before spending a Bedrock call.
        val inputChars = rendered.system.length + rendered.user.length
        if (inputChars > tuning.maxInputChars) {
            logger.warn {
                "review dimension=$dimension outcome=$OUTCOME_INPUT_CAP " +
                    "(inputChars=$inputChars maxInputChars=${tuning.maxInputChars}; 0 Bedrock calls)"
            }
            return insufficientBasis(dimension, "The review input exceeded the maximum supported size.")
        }

        return reviewWithSelfCorrection(dimension, rendered)
    }

    /**
     * Bounded self-correction loop around [invoke] + validation (Req 9.2/9.7), wrapped in fail-safe
     * Bedrock-error handling (Req 9.3/9.4).
     *
     * Attempt 1 uses [rendered] as-is. On [SchemaResult.Invalid], the specific (content-free) reason is
     * appended to the user prompt as corrective feedback and [invoke] is re-entered, for up to
     * [ReviewTuning.maxRetries] additional attempts. `maxRetries = 0` therefore means exactly one
     * attempt and no retry. After the final invalid attempt a fail-safe `INSUFFICIENT_BASIS` is
     * returned — invalid content is never served.
     *
     * Any Bedrock/SDK failure at any attempt (throttling, access denied, timeout, transport) is caught
     * and converted to the same fail-safe `INSUFFICIENT_BASIS`: the exception is logged (object only,
     * no payload) and never propagated, and its text never reaches a caller-facing field. Coroutine
     * cancellation and non-`Exception` `Throwable`s are rethrown so structured concurrency and fatal
     * errors are not masked.
     */
    private suspend fun reviewWithSelfCorrection(
        dimension: ReviewDimension,
        rendered: PromptBuilderService.RenderedPrompt,
    ): Assessment {
        var prompt = rendered
        // total attempts = maxRetries + 1; attempt 0 is the initial try, attempts 1..maxRetries retry.
        for (attempt in 0..tuning.maxRetries) {
            val attemptNumber = attempt + 1
            val invocation = try {
                invoke(prompt)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Log the exception object only (stack trace), never any payload or raw error text.
                logger.warn(e) {
                    "review dimension=$dimension outcome=$OUTCOME_BEDROCK_ERROR attempt=$attemptNumber (failing safe)"
                }
                return insufficientBasis(dimension, FAILED_EXPLANATION)
            }

            when (val result = outputValidator.validate(dimension, invocation.text)) {
                is SchemaResult.Ok -> {
                    val assessment = result.assessment
                    logger.info {
                        "review dimension=$dimension outcome=$OUTCOME_SUCCESS attempt=$attemptNumber " +
                            "verdict=${assessment.verdict} evidenceBasis=${assessment.evidenceBasis} " +
                            "confidence=${assessment.confidence} depthOfKnowledge=${assessment.depthOfKnowledge} " +
                            invocation.metricsSummary()
                    }
                    return assessment
                }

                is SchemaResult.Invalid -> {
                    // The full reason feeds back to the model as corrective feedback (never logged
                    // verbatim); the log carries only a short, validator-authored failure tag.
                    logger.warn {
                        "review dimension=$dimension outcome=$OUTCOME_SCHEMA_INVALID attempt=$attemptNumber " +
                            "reasonTag=${result.reason.failureTag()} " + invocation.metricsSummary()
                    }
                    prompt = rendered.withCorrectiveFeedback(result.reason)
                }
            }
        }

        // Self-correction exhausted: never serve invalid content (Req 7.4/7.5/9.3).
        logger.warn {
            "review dimension=$dimension outcome=$OUTCOME_RETRIES_EXHAUSTED " +
                "attempts=${tuning.maxRetries + 1} (failing safe)"
        }
        return insufficientBasis(dimension, FAILED_EXPLANATION)
    }

    /**
     * Append the validator's specific failure [reason] to the user prompt as corrective feedback for
     * the next attempt. The system prompt is unchanged; only the user message is extended.
     */
    private fun PromptBuilderService.RenderedPrompt.withCorrectiveFeedback(reason: String): PromptBuilderService.RenderedPrompt =
        copy(
            user = user + "\n\nYour previous response was rejected: $reason\n" +
                "Return a corrected response that satisfies the required output schema.",
        )

    /**
     * Invoke the Converse API once with server-owned parameters. The system prompt carries the honesty
     * rules; the rendered user prompt is the only message. This is the single seam the bounded
     * self-correction loop re-enters with corrective feedback.
     */
    private suspend fun invoke(rendered: PromptBuilderService.RenderedPrompt): InvocationResult {
        val request = ConverseRequest {
            modelId = this@BedrockReviewAdapter.modelId
            system = listOf(SystemContentBlock.Text(rendered.system))
            messages = listOf(
                Message {
                    role = ConversationRole.User
                    content = listOf(ContentBlock.Text(rendered.user))
                },
            )
            inferenceConfig {
                maxTokens = tuning.maxTokens
                temperature = tuning.temperature
            }
        }
        val response = client.converse(request)
        val text = response.output!!.asMessage().content.first().asText()
        // Carry only content-free Converse telemetry forward for logging (Req 8.7): token counts and
        // call latency, never any part of the request or response payload.
        return InvocationResult(
            text = text,
            inputTokens = response.usage?.inputTokens,
            outputTokens = response.usage?.outputTokens,
            totalTokens = response.usage?.totalTokens,
            latencyMs = response.metrics?.latencyMs,
        )
    }

    /**
     * A single Converse invocation's result: the model's raw [text] plus content-free telemetry
     * (token counts and latency from the Converse `usage`/`metrics`). The telemetry is safe to log; the
     * [text] is never logged (only its validated [Assessment] fields are).
     */
    private data class InvocationResult(
        val text: String,
        val inputTokens: Int?,
        val outputTokens: Int?,
        val totalTokens: Int?,
        val latencyMs: Long?,
    ) {
        /** Content-free `key=value` telemetry fragment for a log line. */
        fun metricsSummary(): String =
            "inputTokens=$inputTokens outputTokens=$outputTokens totalTokens=$totalTokens latencyMs=$latencyMs"
    }

    /**
     * The single fail-safe [Assessment] builder, reused by every non-success path (kill switch, input
     * cap, self-correction exhausted, Bedrock error). It is `INSUFFICIENT_BASIS` with no confidence and
     * no suggestions — consistent with [Assessment]'s honesty invariant — and carries only a safe,
     * generic [explanation]; no raw error text or caller content ever reaches it.
     */
    private fun insufficientBasis(dimension: ReviewDimension, explanation: String): Assessment =
        Assessment(
            dimension = dimension,
            verdict = Verdict.INSUFFICIENT_BASIS,
            explanation = explanation,
            evidenceBasis = EvidenceBasis.INSUFFICIENT_BASIS,
            confidence = null,
        )

    private companion object {
        /** Generic, content-free explanation for the Bedrock-error and retry-exhausted fail-safe paths. */
        const val FAILED_EXPLANATION = "The review could not be completed."

        // Stable, content-free outcome tags for structured logging (Req 8.7). Each log line carries
        // exactly one `outcome=` so the pipeline's result is greppable without any payload.
        const val OUTCOME_SUCCESS = "success"
        const val OUTCOME_SCHEMA_INVALID = "schema-invalid"
        const val OUTCOME_BEDROCK_ERROR = "bedrock-error"
        const val OUTCOME_KILL_SWITCH = "kill-switch"
        const val OUTCOME_INPUT_CAP = "input-cap"
        const val OUTCOME_RETRIES_EXHAUSTED = "retries-exhausted"

        /**
         * Reduce a validator-authored failure [String] to a short, content-free tag for logging: the
         * leading field name of the validation message (e.g. `verdict`, `evidenceBasis`,
         * `depthOfKnowledge`, `confidence`, `explanation`, `dimension`, `output`, `response`). The
         * validator's messages are already content-free, but this keeps the log line to a stable, short
         * token and never emits the (quoted) offending value the reason may contain.
         */
        private fun String.failureTag(): String =
            trim().substringBefore(' ').ifBlank { "unknown" }
    }
}
