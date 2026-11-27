package nl.vintik.examspector.agent.application.decision

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.Tag
import net.jqwik.api.Tuple
import nl.vintik.examspector.agent.domain.model.ProposalId
import nl.vintik.examspector.agent.domain.model.ProposedOption
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.QuestionChange
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.SecurityFindingKind
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.Verdict
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Property 24: Free text is bounded.
 *
 * For any agent-authored proposal, change list and findings, every Agent_Free_Text field in the assembled
 * report is within its [FreeTextBounds] limit, every collection count is within bounds, and each
 * truncation produces exactly one security finding.
 *
 * **Validates: Requirements 3.6, 18.10**
 */
@Tag("Property 24")
class FreeTextBoundedProperty {
    private val original = QuestionUnderReview(
        stem = "Original?",
        options = listOf(QuestionOption("a", "A", true, "why a"), QuestionOption("b", "B", false, "why b")),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )

    /** Lengths of every agent-authored text; the lists' sizes are the collection counts. */
    data class Case(
        val stem: Int,
        val options: List<Pair<Int, Int>>,
        val changes: List<Pair<Int, Int>>,
        val findings: List<Int>,
    )

    /** Lengths clustered around the limit, so both sides of every boundary are hit. */
    private fun lengths(limit: Int): Arbitrary<Int> = Arbitraries.frequencyOf(
        Tuple.of(2, Arbitraries.just(limit - 1)),
        Tuple.of(2, Arbitraries.just(limit)),
        Tuple.of(2, Arbitraries.just(limit + 1)),
        Tuple.of(4, Arbitraries.integers().between(1, limit + 40)),
    )

    private fun counts(limit: Int): Arbitrary<Int> = Arbitraries.frequencyOf(
        Tuple.of(1, Arbitraries.just(limit)),
        Tuple.of(1, Arbitraries.just(limit + 1)),
        Tuple.of(3, Arbitraries.integers().between(0, limit + 5)),
    )

    @Provide
    fun cases(): Arbitrary<Case> {
        val option = Combinators.combine(
            lengths(FreeTextBounds.Field.OPTION_TEXT.maxChars),
            lengths(FreeTextBounds.Field.OPTION_EXPLANATION.maxChars),
        ).`as` { t, e -> t to e }
        val change = Combinators.combine(
            lengths(FreeTextBounds.Field.CHANGE_WHAT.maxChars),
            lengths(FreeTextBounds.Field.CHANGE_WHY.maxChars),
        ).`as` { what, why -> what to why }
        return Combinators.combine(
            lengths(FreeTextBounds.Field.STEM.maxChars),
            counts(FreeTextBounds.Collection.OPTIONS.maxItems).flatMap { n ->
                option.list().ofSize(maxOf(n, ProposedQuestion.MIN_OPTIONS))
            },
            counts(FreeTextBounds.Collection.CHANGES.maxItems).flatMap { n -> change.list().ofSize(n) },
            counts(FreeTextBounds.Collection.AGENT_FINDINGS.maxItems).flatMap { n ->
                lengths(FreeTextBounds.Field.AGENT_FINDING.maxChars).list().ofSize(n)
            },
        ).`as` { s, o, c, f -> Case(s, o, c, f) }
    }

    private fun text(length: Int) = "x".repeat(maxOf(length, 1))

    private fun review() = ObservedCall(
        ToolResult.Succeeded(ToolName.REVIEW_QUESTION, ToolPayload.Opaque),
        ObservedToolBody.Review(QuestionDigest.of(original), ReviewOutcome.Reviewed(reportWith(Verdict.FAIL))),
    )

    private fun revalidate(question: ProposedQuestion) = ObservedCall(
        ToolResult.Succeeded(ToolName.REVALIDATE_CORRECTED_QUESTION, ToolPayload.Opaque),
        ObservedToolBody.Revalidation(
            question,
            RevalidationResult(StructuralOutcome.Valid, reportWith(Verdict.PASS), complete = true),
        ),
    )

    @Property(tries = 300)
    fun `every free text field and count is bounded and each truncation is exactly one finding`(
        @ForAll("cases") case: Case,
    ) {
        val question = ProposedQuestion(
            stem = text(case.stem),
            options = case.options.mapIndexed { i, (t, e) -> ProposedOption("o$i", text(t), i == 0, text(e)) },
            format = QuestionFormat.MULTIPLE_CHOICE,
        )
        val report = ReportAssembler.assemble(
            ReportAssembler.Input(
                original = original,
                run = ObservedRun(listOf(review(), revalidate(question))),
                maxAttempts = 3,
                proposalId = ProposalId("p-1"),
                agentChanges = case.changes.map { (w, y) -> QuestionChange("stem", text(w), text(y)) },
                agentFindings = case.findings.map { text(it) },
            ),
        )

        val proposal = assertNotNull(report.proposal)
        assertTrue(proposal.question.stem.length <= FreeTextBounds.Field.STEM.maxChars)
        assertTrue(proposal.question.options.size <= FreeTextBounds.Collection.OPTIONS.maxItems)
        proposal.question.options.forEach {
            assertTrue(it.text.length <= FreeTextBounds.Field.OPTION_TEXT.maxChars)
            assertTrue(it.explanation.length <= FreeTextBounds.Field.OPTION_EXPLANATION.maxChars)
        }
        assertTrue(report.changes.size <= FreeTextBounds.Collection.CHANGES.maxItems)
        report.changes.forEach {
            assertTrue(it.what.length <= FreeTextBounds.Field.CHANGE_WHAT.maxChars)
            assertTrue(it.why.length <= FreeTextBounds.Field.CHANGE_WHY.maxChars)
        }
        val agent = report.unresolvedFindings.filter { it.reason == ReportAssembler.AGENT_REPORTED }
        assertTrue(agent.size <= FreeTextBounds.Collection.AGENT_FINDINGS.maxItems)
        agent.forEach { assertTrue(it.finding.length <= FreeTextBounds.Field.AGENT_FINDING.maxChars) }

        assertTrue(report.securityFindings.all { it.kind == SecurityFindingKind.FREE_TEXT_TRUNCATED })
        assertEquals(expectedSources(case).sorted(), report.securityFindings.map { it.source }.sorted())
    }

    /** One entry per field over its limit (among kept items) and one per collection over its count. */
    private fun expectedSources(case: Case): List<String> = buildList {
        fun over(field: FreeTextBounds.Field, length: Int) {
            if (length > field.maxChars) add("output:${field.name}")
        }
        over(FreeTextBounds.Field.STEM, case.stem)
        if (case.options.size > FreeTextBounds.Collection.OPTIONS.maxItems) add("output:OPTIONS")
        case.options.take(FreeTextBounds.Collection.OPTIONS.maxItems).forEach { (t, e) ->
            over(FreeTextBounds.Field.OPTION_TEXT, t)
            over(FreeTextBounds.Field.OPTION_EXPLANATION, e)
        }
        if (case.changes.size > FreeTextBounds.Collection.CHANGES.maxItems) add("output:CHANGES")
        case.changes.take(FreeTextBounds.Collection.CHANGES.maxItems).forEach { (w, y) ->
            over(FreeTextBounds.Field.CHANGE_WHAT, w)
            over(FreeTextBounds.Field.CHANGE_WHY, y)
        }
        if (case.findings.size > FreeTextBounds.Collection.AGENT_FINDINGS.maxItems) add("output:AGENT_FINDINGS")
        case.findings.take(FreeTextBounds.Collection.AGENT_FINDINGS.maxItems).forEach {
            over(FreeTextBounds.Field.AGENT_FINDING, it)
        }
    }
}
