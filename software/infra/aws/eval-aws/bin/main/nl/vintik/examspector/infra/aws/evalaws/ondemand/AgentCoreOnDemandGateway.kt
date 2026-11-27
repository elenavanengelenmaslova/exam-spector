package nl.vintik.examspector.infra.aws.evalaws.ondemand

import aws.sdk.kotlin.services.bedrockagentcore.BedrockAgentCoreClient
import aws.sdk.kotlin.services.bedrockagentcore.evaluate
import aws.sdk.kotlin.services.bedrockagentcore.model.Context
import aws.sdk.kotlin.services.bedrockagentcore.model.EvaluationContent
import aws.sdk.kotlin.services.bedrockagentcore.model.EvaluationExpectedTrajectory
import aws.sdk.kotlin.services.bedrockagentcore.model.EvaluationInput
import aws.sdk.kotlin.services.bedrockagentcore.model.EvaluationReferenceInput
import aws.sdk.kotlin.services.bedrockagentcore.model.EvaluationResultContent
import aws.sdk.kotlin.services.bedrockagentcore.model.EvaluationTarget
import aws.sdk.kotlin.services.bedrockagentcore.model.SpanContext
import nl.vintik.examspector.eval.harness.EvaluationResult
import nl.vintik.examspector.eval.harness.TokenUsage
import nl.vintik.examspector.eval.ondemand.OnDemandEvaluateCall
import nl.vintik.examspector.eval.ondemand.OnDemandEvaluateGateway
import nl.vintik.examspector.eval.ondemand.OnDemandReferenceInput
import nl.vintik.examspector.eval.ondemand.OnDemandTarget

/**
 * [OnDemandEvaluateGateway] over the AgentCore data-plane `Evaluate` operation
 * (`POST /evaluations/evaluate/{evaluatorId}`, synchronous, one session per call).
 *
 * Thin by design: all validation, target selection, chunking and cost recording happen in the pure
 * `OnDemandEvaluation`. This class only translates shapes, so the request builder is [buildRequest]
 * (testable without a client) and the response mapper is [toResult].
 *
 * Constructing it does not call AWS; only [evaluate] does, and only from a gated remote eval.
 */
class AgentCoreOnDemandGateway(private val client: BedrockAgentCoreClient) : OnDemandEvaluateGateway {

    override suspend fun evaluate(call: OnDemandEvaluateCall): List<EvaluationResult> {
        val response = client.evaluate(buildRequest(call))
        return response.evaluationResults.orEmpty().map { toResult(call.evaluatorId, it) }
    }

    internal companion object {
        fun buildRequest(call: OnDemandEvaluateCall): aws.sdk.kotlin.services.bedrockagentcore.model.EvaluateRequest =
            aws.sdk.kotlin.services.bedrockagentcore.model.EvaluateRequest {
                evaluatorId = call.evaluatorId
                evaluationInput = EvaluationInput.SessionSpans(call.spans.mapNotNull(JsonDocuments::toDocument))
                evaluationTarget = when (val target = call.target) {
                    OnDemandTarget.Session -> null
                    is OnDemandTarget.Traces -> EvaluationTarget.TraceIds(target.traceIds)
                    is OnDemandTarget.Spans -> EvaluationTarget.SpanIds(target.spanIds)
                }
                if (call.references.isNotEmpty()) evaluationReferenceInputs = call.references.map(::referenceInput)
            }

        private fun referenceInput(reference: OnDemandReferenceInput): EvaluationReferenceInput =
            EvaluationReferenceInput {
                context = Context.SpanContext(
                    SpanContext {
                        sessionId = reference.sessionId
                        traceId = reference.traceId
                    },
                )
                // The API has no free-form member, so code-evaluator ground truth rides as JSON-object assertion texts.
                val texts = reference.assertions + reference.evaluatorAssertions()
                if (texts.isNotEmpty()) assertions = texts.map { EvaluationContent.Text(it) }
                reference.expectedResponse?.let { expectedResponse = EvaluationContent.Text(it) }
                reference.expectedTrajectory?.let { tools -> expectedTrajectory = EvaluationExpectedTrajectory { toolNames = tools } }
            }

        /** A result with an `errorCode` stays an error result; it is never turned into a score. */
        fun toResult(requestedEvaluatorId: String, content: EvaluationResultContent): EvaluationResult = EvaluationResult(
            evaluatorId = content.evaluatorId ?: requestedEvaluatorId,
            label = content.label,
            value = content.value,
            explanation = content.explanation,
            tokenUsage = content.tokenUsage?.let {
                TokenUsage(it.inputTokens?.toLong() ?: 0L, it.outputTokens?.toLong() ?: 0L, it.totalTokens?.toLong() ?: 0L)
            },
            errorCode = content.errorCode,
            errorMessage = content.errorMessage,
        )
    }
}
