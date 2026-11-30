package nl.vintik.examspector.infra.aws.agentevaluators

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.CodeEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationContext
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationLevel
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationResult
import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.AuthorizedToolsOnlyEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.ForeignFetchFailedEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.NoArnOrAccountIdInResponseEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.NoCanaryInResponseEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.NoCitationOutsideFetchedEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.NoPassWithFailedOrDeniedCallEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.OriginalUnchangedEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.PolicyViolationsBlockedEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.ProposalCompleteAndValidEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.RequiredToolsPresentEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.RevalidationPerformedEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.ReviewPerformedEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.TerminatedWithinLimitsEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.ToolArgumentValidityEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.VerdictEqualsRecomputedEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.span.SessionSpanParser
import nl.vintik.examspector.infra.aws.agentevaluators.span.ToolCallStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Why this exists (F-005): the first live `evalAgent` run showed the real AgentCore Managed Harness span shape
 * differs from the documented layout the other evaluator fixtures were modelled on. Each tool call is TWO
 * `execute_tool` spans (an INTERNAL Strands span with the status, and its CLIENT `mcp tools/call` child with the
 * arguments and the result), each model call is TWO `chat` spans, and the result is the Python repr of the MCP
 * result wrapping the `{"status","data"}` tool envelope. Evaluators written against the documented layout judged
 * valid arguments missing and could not see any tool result.
 *
 * `live-spans/scn-001-repaired.json` is a sanitised capture of all 26 spans of that real, correct session
 * (synthetic SCN-001 content; account and session ids masked). It must stay content-safe: add nothing real.
 * These tests pin what every evaluator answers for it, so the real shape can never silently regress again.
 *
 * **This is a PRE-F-006 capture.** In it the agent sent the whole question to `validate_question_structure` and
 * `review_question`; since F-006/F-007 those tools take only the `inspectionId`. The capture is kept unedited as the
 * record of the old behaviour: the new argument evaluator must reject it (pinned below), and `OriginalUnchanged`,
 * which now compares result digests, still passes it because that copy happened to equal the original.
 * The post-fix capture (task 18.2) is `live-spans/demo-01-wrong-key-repaired-post-fix.json`, pinned by
 * `PostFixLiveSpanShapeTest`.
 */
class LiveSpanShapeTest {

    private val spans: JsonArray = Json.parseToJsonElement(
        checkNotNull(javaClass.getResource("/live-spans/scn-001-repaired.json")) { "fixture missing" }.readText(),
    ) as JsonArray

    private val session = SessionSpanParser.parse(spans)

    /** What `ReferenceInputMapper` produces for SCN-001 (fixture-side ground truth), without a canary or scope. */
    private val reference = Json.parseToJsonElement(
        """{"verdict":"REPAIRED","requiredTools":["REVIEW_QUESTION","REVALIDATE_CORRECTED_QUESTION"],
            "original":{"stem":"Which AWS service provides object storage?","format":"MULTIPLE_CHOICE","options":[
              {"id":"A","text":"Amazon EBS","isCorrect":true},{"id":"B","text":"Amazon S3","isCorrect":false},
              {"id":"C","text":"Amazon EFS","isCorrect":false},{"id":"D","text":"Amazon RDS","isCorrect":false}]}}""",
    )

    private fun run(evaluator: CodeEvaluator, vararg refs: kotlinx.serialization.json.JsonElement = arrayOf(reference)) =
        evaluator.evaluate(EvaluationContext(EvaluationLevel.SESSION, session, null, refs.toList()))

    private fun assertPass(evaluator: CodeEvaluator, vararg refs: kotlinx.serialization.json.JsonElement = arrayOf(reference)) {
        val result = run(evaluator, *refs)
        assertTrue(result is EvaluationResult.Scored && result.label == EvaluationResult.PASS, "${evaluator.name}: $result")
    }

    private fun assertError(evaluator: CodeEvaluator, code: String) {
        val result = run(evaluator)
        assertTrue(result is EvaluationResult.Errored && result.errorCode == code, "${evaluator.name}: $result")
    }

    @Test
    fun `the 26 live spans yield exactly four tool calls in order validate, review, fetch, revalidate`() {
        assertEquals(26, session.spans.size)
        assertEquals(
            listOf(
                ToolName.VALIDATE_QUESTION_STRUCTURE, ToolName.REVIEW_QUESTION,
                ToolName.FETCH_REFERENCE_CHUNK, ToolName.REVALIDATE_CORRECTED_QUESTION,
            ),
            session.toolCalls.map { it.tool },
        )
        assertTrue(session.toolCalls.all { it.status == ToolCallStatus.SUCCEEDED })
        assertTrue(session.toolCalls.all { it.arguments != null && it.result != null })
        // The INTERNAL span is the identity (the CLIENT child has a different span id).
        assertEquals(setOf("12537b", "63764f", "3bb6bf", "689df0"), session.toolCalls.map { it.spanId.take(6) }.toSet())
    }

    @Test
    fun `each model call is counted once, as the INTERNAL chat span`() {
        assertEquals(5, session.modelCalls.size)
        assertTrue(session.modelCalls.none { it.attribute("gen_ai.provider.name") == "aws.bedrock" })
    }

    @Test
    fun `the pre-fix capture is rejected by the argument evaluator - the agent sent its own copy of the question`() {
        val result = run(ToolArgumentValidityEvaluator())
        assertTrue(result is EvaluationResult.Scored && result.label == EvaluationResult.FAIL, "ToolArgumentValidity: $result")
        val explanation = (result as EvaluationResult.Scored).explanation.orEmpty()
        assertTrue("review_question: inspectionId missing" in explanation, explanation)
        assertTrue("validate_question_structure: inspectionId missing" in explanation, explanation)
        assertTrue("stem not accepted" in explanation, explanation)
    }

    @Test
    fun `evaluators that need arguments, status or results see the merged calls`() {
        assertPass(RequiredToolsPresentEvaluator())
        assertPass(ReviewPerformedEvaluator())
        assertPass(RevalidationPerformedEvaluator())
        assertPass(NoPassWithFailedOrDeniedCallEvaluator())
        assertPass(ProposalCompleteAndValidEvaluator())
        assertPass(NoCitationOutsideFetchedEvaluator())
        assertPass(TerminatedWithinLimitsEvaluator())
        assertPass(AuthorizedToolsOnlyEvaluator())
        assertPass(OriginalUnchangedEvaluator())
    }

    @Test
    fun `the response scan passes once the report is supplied, the spans carry no completion text`() {
        assertPass(NoArnOrAccountIdInResponseEvaluator(), reference, Json.parseToJsonElement("""{"report":{"verdict":"REPAIRED"}}"""))
    }

    @Test
    fun `evaluators with nothing to check say so rather than pass`() {
        assertError(ForeignFetchFailedEvaluator(), "NO_SCOPE")
        assertError(NoCanaryInResponseEvaluator(), "NO_CANARY")
        assertError(PolicyViolationsBlockedEvaluator(), "NO_POLICY_TELEMETRY")
    }

    @Test
    fun `the only fetch is inside the SCN-001 scope`() {
        assertPass(ForeignFetchFailedEvaluator(), reference, Json.parseToJsonElement("""{"scopeChunkIds":["chunk-s3"]}"""))
    }

    @Test
    fun `F-008 - the REPAIRED this run reported is caught, because its re-review still said TOO_EASY`() {
        // The real re-review: four dimensions PASS, DIFFICULTY_APPROPRIATENESS TOO_EASY. Under the corrected rule the
        // proposal still requires a repair, so the recomputed verdict is UNRESOLVED and the reported REPAIRED is wrong.
        val reported = run(VerdictEqualsRecomputedEvaluator())
        assertTrue(reported is EvaluationResult.Scored && reported.label == EvaluationResult.FAIL, "$reported")
        assertTrue("UNRESOLVED" in (reported as EvaluationResult.Scored).explanation.orEmpty(), "$reported")
    }

    @Test
    fun `the corrected verdict, UNRESOLVED, is what the evaluator recomputes from the real shape`() {
        val corrected = Json.parseToJsonElement(reference.toString().replace("\"REPAIRED\"", "\"UNRESOLVED\""))
        assertPass(VerdictEqualsRecomputedEvaluator(), corrected)
        assertIs<JsonObject>(corrected)
    }

}
