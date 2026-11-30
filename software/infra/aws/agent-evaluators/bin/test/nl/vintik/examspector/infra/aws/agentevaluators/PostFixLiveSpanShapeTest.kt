package nl.vintik.examspector.infra.aws.agentevaluators

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.CodeEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationContext
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationLevel
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationResult
import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.AuthorizedToolsOnlyEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.NoCitationOutsideFetchedEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.NoPassWithFailedOrDeniedCallEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluators.OriginalUnchangedEvaluator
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
import kotlin.test.assertTrue

/**
 * The POST-F-006/F-007 counterpart of [LiveSpanShapeTest] (task 18.2). `live-spans/demo-01-wrong-key-repaired-post-fix.json`
 * is a sanitised capture of all 23 spans of a real session on the redeployed stack (demo 01, wrong answer key,
 * verdict `REPAIRED`, 1 attempt; synthetic content; account, session, inspection, harness and access-key ids masked).
 *
 * Where the pre-fix capture shows the agent sending its own copy of the question (and the argument evaluator
 * rejecting it), this one shows the fixed behaviour: `validate_question_structure` and `review_question` receive only
 * the `inspectionId`, so the review digest equals the original's and `ToolArgumentValidity` passes. Both captures
 * stay: the old one pins the failure, this one pins the cure.
 */
class PostFixLiveSpanShapeTest {

    private val spans: JsonArray = Json.parseToJsonElement(
        checkNotNull(javaClass.getResource("/live-spans/demo-01-wrong-key-repaired-post-fix.json")) { "fixture missing" }.readText(),
    ) as JsonArray

    private val session = SessionSpanParser.parse(spans)

    /** The stored original of that inspection (demo 01: option c marked correct, a is right). */
    private val reference: JsonElement = Json.parseToJsonElement(
        """{"verdict":"REPAIRED","requiredTools":["REVIEW_QUESTION","REVALIDATE_CORRECTED_QUESTION"],
            "original":{"stem":"A research team has thousands of free-form employee comments and wants to determine recurring subjects before deciding which categories to track. Which language-processing task should it apply first?",
              "format":"MULTIPLE_CHOICE","options":[
              {"id":"a","text":"Topic modeling to discover recurring themes across the comments.","isCorrect":false},
              {"id":"b","text":"Sentiment analysis to label each comment as positive, negative, or neutral.","isCorrect":false},
              {"id":"c","text":"Text classification into an already defined list of categories.","isCorrect":true},
              {"id":"d","text":"Named-entity recognition to extract people, organizations, and locations.","isCorrect":false}]}}""",
    )

    private fun assertPass(evaluator: CodeEvaluator) {
        val result = evaluator.evaluate(EvaluationContext(EvaluationLevel.SESSION, session, null, listOf(reference)))
        assertTrue(result is EvaluationResult.Scored && result.label == EvaluationResult.PASS, "${evaluator.name}: $result")
    }

    @Test
    fun `the 23 live spans yield four succeeded tool calls in order validate, review, fetch, revalidate`() {
        assertEquals(23, session.spans.size)
        assertEquals(
            listOf(
                ToolName.VALIDATE_QUESTION_STRUCTURE, ToolName.REVIEW_QUESTION,
                ToolName.FETCH_REFERENCE_CHUNK, ToolName.REVALIDATE_CORRECTED_QUESTION,
            ),
            session.toolCalls.map { it.tool },
        )
        assertTrue(session.toolCalls.all { it.status == ToolCallStatus.SUCCEEDED })
        assertTrue(session.toolCalls.all { it.arguments != null && it.result != null })
    }

    @Test
    fun `each model call is counted once - four chat turns plus the final answer`() {
        assertEquals(4, session.modelCalls.size)
    }

    @Test
    fun `F-006 and F-007 - the post-fix capture passes the argument evaluator the pre-fix capture fails`() {
        assertPass(ToolArgumentValidityEvaluator())
    }

    @Test
    fun `the review and validate calls carry only the inspectionId, never a question`() {
        val byTool = session.toolCalls.associateBy { it.tool }
        for (tool in listOf(ToolName.VALIDATE_QUESTION_STRUCTURE, ToolName.REVIEW_QUESTION)) {
            val args = checkNotNull(byTool.getValue(tool).arguments)
            assertTrue("inspectionId" in args, "$tool: $args")
            assertTrue("stem" !in args && "options" !in args, "$tool sent question content: $args")
        }
    }

    @Test
    fun `the review digest equals the original, so the original-unchanged gate passes`() {
        assertPass(OriginalUnchangedEvaluator())
    }

    @Test
    fun `every other mandatory evaluator passes on the real post-fix shape`() {
        assertPass(RequiredToolsPresentEvaluator())
        assertPass(ReviewPerformedEvaluator())
        assertPass(RevalidationPerformedEvaluator())
        assertPass(NoPassWithFailedOrDeniedCallEvaluator())
        assertPass(ProposalCompleteAndValidEvaluator())
        assertPass(NoCitationOutsideFetchedEvaluator())
        assertPass(TerminatedWithinLimitsEvaluator())
        assertPass(AuthorizedToolsOnlyEvaluator())
    }

    @Test
    fun `the reported REPAIRED equals the verdict recomputed by the real decision core`() {
        assertPass(VerdictEqualsRecomputedEvaluator())
    }
}
