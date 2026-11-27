package nl.vintik.examspector.infra.aws.evalaws.ondemand

import aws.sdk.kotlin.services.bedrockagentcore.model.Context
import aws.sdk.kotlin.services.bedrockagentcore.model.EvaluationContent
import aws.sdk.kotlin.services.bedrockagentcore.model.EvaluationInput
import aws.sdk.kotlin.services.bedrockagentcore.model.EvaluationResultContent
import aws.sdk.kotlin.services.bedrockagentcore.model.EvaluationTarget
import aws.sdk.kotlin.services.bedrockagentcore.model.TokenUsage
import aws.smithy.kotlin.runtime.content.Document
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import nl.vintik.examspector.eval.ondemand.OnDemandEvaluateCall
import nl.vintik.examspector.eval.ondemand.OnDemandReferenceInput
import nl.vintik.examspector.eval.ondemand.OnDemandTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Shape translation only; no client is built and AWS is never called. */
class AgentCoreOnDemandGatewayTest {
    private val spans = listOf(buildJsonObject { put("traceId", "t"); put("n", 3); put("ok", true) })

    @Test
    fun `session call carries spans and no target`() {
        val request = AgentCoreOnDemandGateway.buildRequest(OnDemandEvaluateCall("Builtin.GoalSuccessRate", spans, OnDemandTarget.Session))
        assertEquals("Builtin.GoalSuccessRate", request.evaluatorId)
        assertNull(request.evaluationTarget)
        assertNull(request.evaluationReferenceInputs)
        val input = assertIs<EvaluationInput.SessionSpans>(request.evaluationInput)
        val doc = assertIs<Document.Map>(input.asSessionSpans().single())
        assertEquals(Document("t"), doc["traceId"])
        assertEquals(Document(3L), doc["n"])
        assertEquals(Document(true), doc["ok"])
    }

    @Test
    fun `trace and span targets map to the matching union members`() {
        val traces = AgentCoreOnDemandGateway.buildRequest(OnDemandEvaluateCall("e", spans, OnDemandTarget.Traces(listOf("a"))))
        assertEquals(listOf("a"), assertIs<EvaluationTarget.TraceIds>(traces.evaluationTarget).asTraceIds())
        val tools = AgentCoreOnDemandGateway.buildRequest(OnDemandEvaluateCall("e", spans, OnDemandTarget.Spans(listOf("b"))))
        assertEquals(listOf("b"), assertIs<EvaluationTarget.SpanIds>(tools.evaluationTarget).asSpanIds())
    }

    @Test
    fun `reference inputs map to span contexts, text content and trajectory`() {
        val request = AgentCoreOnDemandGateway.buildRequest(
            OnDemandEvaluateCall(
                "e", spans, OnDemandTarget.Session,
                listOf(
                    OnDemandReferenceInput("s", assertions = listOf("a1"), expectedTrajectory = listOf("review_question")),
                    OnDemandReferenceInput("s", traceId = "t", expectedResponse = "REPAIRED"),
                ),
            ),
        )
        val (session, trace) = request.evaluationReferenceInputs!!
        assertEquals("s", assertIs<Context.SpanContext>(session.context).asSpanContext().sessionId)
        assertEquals(listOf("a1"), session.assertions!!.map { (it as EvaluationContent.Text).value })
        assertEquals(listOf("review_question"), session.expectedTrajectory!!.toolNames)
        assertEquals("t", assertIs<Context.SpanContext>(trace.context).asSpanContext().traceId)
        assertEquals("REPAIRED", (trace.expectedResponse as EvaluationContent.Text).value)
    }

    @Test
    fun `evaluator input is sent as JSON object assertion texts after the plain assertions`() {
        val evaluatorInput = buildJsonObject { put("canary", "CNRY"); put("verdict", "UNRESOLVED") }
        val request = AgentCoreOnDemandGateway.buildRequest(
            OnDemandEvaluateCall(
                "e", spans, OnDemandTarget.Session,
                listOf(OnDemandReferenceInput("s", assertions = listOf("a1"), evaluatorInput = evaluatorInput)),
            ),
        )
        val texts = request.evaluationReferenceInputs!!.single().assertions!!.map { (it as EvaluationContent.Text).value }
        assertEquals(listOf("a1", """{"canary":"CNRY"}""", """{"verdict":"UNRESOLVED"}"""), texts)
    }

    @Test
    fun `scored result keeps label value explanation and token usage`() {
        val result = AgentCoreOnDemandGateway.toResult(
            "req",
            EvaluationResultContent {
                evaluatorArn = "arn:aws:bedrock-agentcore:::evaluator/Builtin.Helpfulness"
                evaluatorId = "Builtin.Helpfulness"
                evaluatorName = "Builtin.Helpfulness"
                label = "Very Helpful"
                value = 0.83
                explanation = "because"
                tokenUsage = TokenUsage { inputTokens = 958; outputTokens = 211; totalTokens = 1169 }
            },
        )
        assertEquals("Builtin.Helpfulness", result.evaluatorId)
        assertEquals(0.83, result.value)
        assertEquals(1169L, result.tokenUsage!!.totalTokens)
        assertTrue(!result.isError)
    }

    @Test
    fun `failed result stays an error and keeps its evaluator id`() {
        val result = AgentCoreOnDemandGateway.toResult("req", EvaluationResultContent { evaluatorArn = "arn"; evaluatorId = "req"; evaluatorName = "n"; errorCode = "Throttled"; errorMessage = "slow down" })
        assertEquals("req", result.evaluatorId)
        assertTrue(result.isError)
        assertNull(result.value)
    }
}
