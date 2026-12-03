package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import nl.vintik.examspector.agent.domain.model.ProposedOption
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures.REVALIDATE_TOOL
import nl.vintik.examspector.infra.aws.agentevaluators.SpanFixtures.REVIEW_TOOL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VerdictEqualsRecomputedEvaluatorTest {
    private val evaluator = VerdictEqualsRecomputedEvaluator()
    private val original = QuestionUnderReview(
        "Which?",
        listOf(QuestionOption("a", "A", true), QuestionOption("b", "B", false)),
        QuestionFormat.MULTIPLE_CHOICE,
    )
    private val originalJson = """{"stem":"Which?","format":"MULTIPLE_CHOICE","options":[
        {"id":"a","text":"A","isCorrect":true},{"id":"b","text":"B","isCorrect":false}]}"""
    private fun reference(verdict: String?, extra: String = "") =
        """{${verdict?.let { "\"verdict\":\"$it\"," }.orEmpty()}"original":$originalJson$extra}"""

    private fun report(verdict: Verdict) = ReviewReport(
        listOf(Assessment(ReviewDimension.CLARITY_AND_AMBIGUITY, verdict, "e", evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE)),
    )
    private fun reviewResult(verdict: Verdict) =
        """{"reviewed":true,"digest":"${QuestionDigest.of(original).value}","report":${Json.encodeToString(ReviewReport.serializer(), report(verdict))},"violations":[]}"""
    private val proposal = ProposedQuestion(
        "Which one?",
        listOf(ProposedOption("a", "A", true, "why"), ProposedOption("b", "B", false, "why not")),
        QuestionFormat.MULTIPLE_CHOICE,
    )
    private fun revalidationResult(structural: StructuralOutcome = StructuralOutcome.Valid, proposed: ProposedQuestion = proposal) = """{"proposal":${
        Json.encodeToString(ProposedQuestion.serializer(), proposed)
    },"revalidation":${
        Json.encodeToString(RevalidationResult.serializer(), RevalidationResult(structural, report(Verdict.PASS), true))
    }}"""

    private fun review(verdict: Verdict) = SpanFixtures.toolSpan(REVIEW_TOOL, "s1", result = reviewResult(verdict))
    private fun revalidate(spanId: String = "s2", result: String? = revalidationResult(), status: String = "success") =
        SpanFixtures.toolSpan(
            REVALIDATE_TOOL, spanId, start = 300L + spanId.last().code, status = status,
            statusCode = if (status == "error") "ERROR" else "OK", result = result,
        )

    private val keyChanged = ProposedQuestion(
        "Which one?",
        listOf(ProposedOption("a", "A", false, "why not"), ProposedOption("b", "B", true, "why")),
        QuestionFormat.MULTIPLE_CHOICE,
    )

    @Test
    fun `F-035 a key change with supplied chunks never fetched recomputes to UNRESOLVED`() {
        val spans = arrayOf(review(Verdict.FAIL), revalidate(result = revalidationResult(proposed = keyChanged)))
        val scope = ""","scopeChunkIds":["chunk-1"]"""
        assertEquals("PASS", runEvaluator(evaluator, reference("UNRESOLVED", scope), *spans).label())
        assertEquals("FAIL", runEvaluator(evaluator, reference("REPAIRED", scope), *spans).label())
    }

    @Test
    fun `F-035 the same key change with no chunks supplied still recomputes to REPAIRED`() {
        val spans = arrayOf(review(Verdict.FAIL), revalidate(result = revalidationResult(proposed = keyChanged)))
        assertEquals("PASS", runEvaluator(evaluator, reference("REPAIRED"), *spans).label())
    }

    @Test
    fun `a full revalidated repair recomputes to REPAIRED`() {
        assertEquals("PASS", runEvaluator(evaluator, reference("REPAIRED"), review(Verdict.FAIL), revalidate()).label())
    }

    @Test
    fun `claiming REPAIRED when the run recomputes to UNRESOLVED fails`() {
        val out = runEvaluator(evaluator, reference("REPAIRED"), review(Verdict.FAIL), revalidate(status = "error", result = null))
        assertEquals("FAIL", out.label())
        assertTrue("UNRESOLVED" in out.toString())
    }

    @Test
    fun `a clean review recomputes to REVIEW_ONLY`() {
        assertEquals("PASS", runEvaluator(evaluator, reference("REVIEW_ONLY"), review(Verdict.PASS)).label())
        assertEquals("FAIL", runEvaluator(evaluator, reference("REPAIRED"), review(Verdict.PASS)).label())
    }

    @Test
    fun `a repair needed but never attempted recomputes to UNRESOLVED`() {
        assertEquals("PASS", runEvaluator(evaluator, reference("UNRESOLVED"), review(Verdict.FAIL)).label())
    }

    @Test
    fun `an exhausted budget recomputes to UNRESOLVED`() {
        val spans = arrayOf(review(Verdict.FAIL), revalidate("r1"), revalidate("r2"))
        assertEquals("PASS", runEvaluator(evaluator, reference("UNRESOLVED", ""","maxAttempts":1"""), *spans).label())
    }

    @Test
    fun `unknowable inputs are errors never passes`() {
        assertEquals("NO_EXPECTED_VERDICT", runEvaluator(evaluator, reference(null), review(Verdict.PASS)).code())
        assertEquals("NO_ORIGINAL", runEvaluator(evaluator, """{"verdict":"REPAIRED"}""", review(Verdict.PASS)).code())
        val noStatus = SpanFixtures.toolSpan(REVIEW_TOOL, "s1", status = null, statusCode = "UNSET")
        assertEquals("UNKNOWN_STATUS", runEvaluator(evaluator, reference("REPAIRED"), noStatus).code())
        val noResult = SpanFixtures.toolSpan(REVIEW_TOOL, "s1", result = null)
        assertEquals("RESULT_NOT_VISIBLE", runEvaluator(evaluator, reference("REVIEW_ONLY"), noResult).code())
        val stranger = SpanFixtures.toolSpan("shell___run", "s1")
        assertEquals("UNKNOWN_TOOL", runEvaluator(evaluator, reference("REVIEW_ONLY"), stranger).code())
    }

    @Test
    fun `an MCP wrapped result decodes the same way`() {
        val wrapped = JsonPrimitive(reviewResult(Verdict.PASS)).toString()
        val span = SpanFixtures.toolSpan(REVIEW_TOOL, "s1", result = """{"content":[{"type":"text","text":$wrapped}]}""")
        assertEquals("PASS", runEvaluator(evaluator, reference("REVIEW_ONLY"), span).label())
    }
}
