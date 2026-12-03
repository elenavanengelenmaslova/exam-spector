package nl.vintik.examspector.agent.application.decision

import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.EvidenceCitation
import nl.vintik.examspector.agent.domain.model.ProposalId
import nl.vintik.examspector.agent.domain.model.ProposedOption
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.QuestionChange
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.agent.domain.model.RepairVerdict
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.SecurityFindingKind
import nl.vintik.examspector.agent.domain.model.StructuralIssue
import nl.vintik.examspector.agent.domain.model.StructuralIssueCode
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.agent.domain.model.InspectionReport
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.ExamContext
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReportAssemblerTest {
    private val original = QuestionUnderReview(
        stem = "Original?",
        options = listOf(QuestionOption("a", "A", true, "why a"), QuestionOption("b", "B", false, "why b")),
        format = QuestionFormat.MULTIPLE_CHOICE,
        examContext = ExamContext(objective = "obj"),
    )
    private val originalDigest = QuestionDigest.of(original)
    private val changed = ProposedQuestion(
        stem = "Better?",
        options = listOf(
            ProposedOption("a", "A", true, "why a"),
            ProposedOption("b", "B", false, "why b"),
        ),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )
    private val sameAsOriginal = ProposedQuestion(
        stem = original.stem,
        options = original.options.map { ProposedOption(it.id, it.text, it.isCorrect, it.explanation!!) },
        format = original.format,
    )
    private val agentChange = QuestionChange("stem", "reworded", "clearer")

    private fun ok(tool: ToolName, body: ObservedToolBody, payload: ToolPayload = ToolPayload.Opaque) =
        ObservedCall(ToolResult.Succeeded(tool, payload), body)

    private fun reviewCall(report: ReviewReport) =
        ok(ToolName.REVIEW_QUESTION, ObservedToolBody.Review(originalDigest, ReviewOutcome.Reviewed(report)))

    private fun revalidateCall(question: ProposedQuestion = changed) = ok(
        ToolName.REVALIDATE_CORRECTED_QUESTION,
        ObservedToolBody.Revalidation(
            question,
            RevalidationResult(StructuralOutcome.Valid, reportWith(Verdict.PASS), complete = true),
        ),
    )

    private fun fetchCall(id: String) = ok(
        ToolName.FETCH_REFERENCE_CHUNK,
        ObservedToolBody.Chunk(ChunkId(id)),
        ToolPayload.ReferenceChunkFetched(ChunkId(id)),
    )

    private fun input(
        calls: List<ObservedCall>,
        maxAttempts: Int = 3,
        changes: List<QuestionChange> = listOf(agentChange),
        citations: List<EvidenceCitation> = emptyList(),
        agentFindings: List<String> = emptyList(),
        proposedContext: ExamContext? = null,
    ) = ReportAssembler.Input(
        original = original,
        run = ObservedRun(calls),
        maxAttempts = maxAttempts,
        proposalId = ProposalId("p-1"),
        agentChanges = changes,
        agentCitations = citations,
        agentFindings = agentFindings,
        proposedExamContext = proposedContext,
    )

    private fun failing() = reportWith(Verdict.FAIL)

    private fun assess(dimension: ReviewDimension, verdict: Verdict, basis: EvidenceBasis) =
        Assessment(dimension, verdict, "x", evidenceBasis = basis)

    private fun reasons(report: InspectionReport) =
        report.unresolvedFindings.map { it.reason }

    @Test
    fun `given a flagged review and a valid proposal when assembled then it is repaired with a computed diff`() {
        val report = ReportAssembler.assemble(input(listOf(reviewCall(failing()), revalidateCall())))

        assertEquals(RepairVerdict.REPAIRED, report.verdict)
        assertEquals(original, report.original)
        assertEquals(listOf("stem"), report.diff.changes.map { it.target })
        assertEquals(listOf(agentChange), report.changes)
        assertEquals(1, report.attempts)
        assertEquals(emptyList(), report.unresolvedFindings)
    }

    @Test
    fun `given a passing review when assembled then it is review only and carries no proposal`() {
        val report = ReportAssembler.assemble(input(listOf(reviewCall(reportWith(Verdict.PASS)), revalidateCall())))

        assertEquals(RepairVerdict.REVIEW_ONLY, report.verdict)
        assertNull(report.proposal)
        assertEquals(emptyList(), report.diff.changes)
    }

    @Test
    fun `given a passing review and an identical proposal when assembled then it is review only with no proposal findings`() {
        // F-033: an unneeded identical proposal and the agent's own findings must not make a clean review UNRESOLVED.
        val report = ReportAssembler.assemble(
            input(
                listOf(reviewCall(reportWith(Verdict.PASS)), revalidateCall(sameAsOriginal)),
                agentFindings = listOf("agent thinks something is off"),
            ),
        )

        assertEquals(RepairVerdict.REVIEW_ONLY, report.verdict)
        assertTrue(ReportAssembler.IDENTICAL_PROPOSAL !in reasons(report))
        assertTrue(ReportAssembler.AGENT_REPORTED !in reasons(report))
    }

    private val keyChanged = changed.copy(
        options = listOf(
            ProposedOption("a", "A", false, "why a"),
            ProposedOption("b", "B", true, "why b"),
        ),
    )

    @Test
    fun `given supplied chunks and a key change with no fetch when assembled then it is unresolved for an unconsulted reference`() {
        // F-032: a changed answer key with supplied reference material that was never fetched is not proven.
        val report = ReportAssembler.assemble(
            input(listOf(reviewCall(failing()), revalidateCall(keyChanged)))
                .copy(scope = ReviewScope(setOf(ChunkId("chunk-1")))),
        )

        assertEquals(RepairVerdict.UNRESOLVED, report.verdict)
        assertTrue(ReportAssembler.REFERENCE_NOT_CONSULTED in reasons(report))
    }

    @Test
    fun `given supplied chunks and a key change after a fetch when assembled then it is repaired`() {
        val report = ReportAssembler.assemble(
            input(listOf(reviewCall(failing()), fetchCall("chunk-1"), revalidateCall(keyChanged)))
                .copy(scope = ReviewScope(setOf(ChunkId("chunk-1")))),
        )

        assertEquals(RepairVerdict.REPAIRED, report.verdict)
        assertTrue(ReportAssembler.REFERENCE_NOT_CONSULTED !in reasons(report))
    }

    @Test
    fun `given an insufficient basis assessment when assembled then one unresolved finding names its dimension`() {
        val review = ReviewReport(
            listOf(
                assess(ReviewDimension.FACTUAL_CORRECTNESS, Verdict.INSUFFICIENT_BASIS, EvidenceBasis.INSUFFICIENT_BASIS),
                assess(ReviewDimension.CLARITY_AND_AMBIGUITY, Verdict.PASS, EvidenceBasis.MODEL_KNOWLEDGE),
            ),
        )
        val report = ReportAssembler.assemble(input(listOf(reviewCall(review))))

        val found = report.unresolvedFindings.filter { it.reason == ReportAssembler.INSUFFICIENT_BASIS }
        assertEquals(listOf(ReviewDimension.FACTUAL_CORRECTNESS), found.map { it.dimension })
    }

    @Test
    fun `given an empty change list and a differing proposal when assembled then one incomplete change list finding`() {
        val report = ReportAssembler.assemble(
            input(listOf(reviewCall(failing()), revalidateCall()), changes = emptyList()),
        )

        assertEquals(1, reasons(report).count { it == ReportAssembler.INCOMPLETE_CHANGE_LIST })
        assertEquals(listOf("stem"), report.diff.changes.map { it.target })
    }

    @Test
    fun `given a proposal identical to the original when assembled then it is unresolved with one finding`() {
        val report = ReportAssembler.assemble(
            input(listOf(reviewCall(failing()), revalidateCall(sameAsOriginal))),
        )

        assertEquals(RepairVerdict.UNRESOLVED, report.verdict)
        assertEquals(1, reasons(report).count { it == ReportAssembler.IDENTICAL_PROPOSAL })
    }

    @Test
    fun `given a proposal with another objective when assembled then a finding is recorded`() {
        val report = ReportAssembler.assemble(
            input(listOf(reviewCall(failing()), revalidateCall()), proposedContext = ExamContext(objective = "other")),
        )

        assertEquals(1, reasons(report).count { it == ReportAssembler.OBJECTIVE_CHANGED })
    }

    @Test
    fun `given the same or unstated objective when assembled then no objective finding`() {
        val calls = listOf(reviewCall(failing()), revalidateCall())

        listOf(ExamContext(objective = "obj"), null).forEach {
            val report = ReportAssembler.assemble(input(calls, proposedContext = it))
            assertEquals(0, reasons(report).count { r -> r == ReportAssembler.OBJECTIVE_CHANGED })
        }
    }

    @Test
    fun `given a call past the budget when assembled then it is unresolved with a budget finding and admitted attempts`() {
        val calls = listOf(reviewCall(failing())) + List(3) { revalidateCall() }
        val report = ReportAssembler.assemble(input(calls, maxAttempts = 2))

        assertEquals(RepairVerdict.UNRESOLVED, report.verdict)
        assertEquals(2, report.attempts)
        assertEquals(1, reasons(report).count { it == ReportAssembler.BUDGET_EXHAUSTED })
    }

    @Test
    fun `given a zero budget when a call is observed then nothing is admitted`() {
        val report = ReportAssembler.assemble(input(listOf(reviewCall(failing()), revalidateCall()), maxAttempts = 0))

        assertEquals(0, report.attempts)
        assertNull(report.proposal)
        assertEquals(RepairVerdict.UNRESOLVED, report.verdict)
    }

    @Test
    fun `given calls exactly at the limit when assembled then no budget finding`() {
        val calls = listOf(reviewCall(failing())) + List(2) { revalidateCall() }
        val report = ReportAssembler.assemble(input(calls, maxAttempts = 2))

        assertEquals(RepairVerdict.REPAIRED, report.verdict)
        assertEquals(0, reasons(report).count { it == ReportAssembler.BUDGET_EXHAUSTED })
    }

    @Test
    fun `given citations when only some were fetched then the rest are stripped with one finding each`() {
        val citations = listOf(
            EvidenceCitation(ChunkId("c1"), "s"),
            EvidenceCitation(ChunkId("c2"), "s"),
            EvidenceCitation(ChunkId("c3"), "s"),
        )
        val failedFetch = ObservedCall(ToolResult.Failed(ToolName.FETCH_REFERENCE_CHUNK, FailureReason.NOT_FOUND), null)
        val report = ReportAssembler.assemble(
            input(listOf(reviewCall(failing()), fetchCall("c1"), failedFetch, revalidateCall()), citations = citations),
        )

        assertEquals(listOf(ChunkId("c1")), report.proposal?.citations?.map { it.chunkId })
        assertEquals(2, reasons(report).count { it == EvidenceLedger.UNSUPPORTED_CITATION })
    }

    @Test
    fun `given no fetched chunk when assembled then only reference support basis is downgraded`() {
        val review = ReviewReport(
            listOf(
                assess(ReviewDimension.REFERENCE_MATERIAL_SUPPORT, Verdict.PASS, EvidenceBasis.SUPPLIED_GUIDELINES),
                assess(ReviewDimension.EXAM_STYLE_ALIGNMENT, Verdict.PASS, EvidenceBasis.SUPPLIED_GUIDELINES),
            ),
        )
        val report = ReportAssembler.assemble(input(listOf(reviewCall(review))))

        val bases = report.review!!.assessments.associate { it.dimension to it.evidenceBasis }
        assertEquals(EvidenceBasis.MODEL_KNOWLEDGE, bases[ReviewDimension.REFERENCE_MATERIAL_SUPPORT])
        assertEquals(EvidenceBasis.SUPPLIED_GUIDELINES, bases[ReviewDimension.EXAM_STYLE_ALIGNMENT])
    }

    @Test
    fun `given a fetched chunk when assembled then reference support basis is kept`() {
        val review = ReviewReport(
            listOf(assess(ReviewDimension.REFERENCE_MATERIAL_SUPPORT, Verdict.PASS, EvidenceBasis.SUPPLIED_GUIDELINES)),
        )
        val report = ReportAssembler.assemble(input(listOf(reviewCall(review), fetchCall("c1"))))

        assertEquals(EvidenceBasis.SUPPLIED_GUIDELINES, report.review!!.assessments.single().evidenceBasis)
    }

    @Test
    fun `given agent reported findings when assembled then they are labelled bounded and never change the verdict`() {
        val calls = listOf(reviewCall(failing()), revalidateCall())
        val long = "x".repeat(FreeTextBounds.Field.AGENT_FINDING.maxChars + 5)
        val withFindings = ReportAssembler.assemble(input(calls, agentFindings = listOf("chunks contradict", long)))
        val without = ReportAssembler.assemble(input(calls))

        assertEquals(without.verdict, withFindings.verdict)
        val agent = withFindings.unresolvedFindings.filter { it.reason == ReportAssembler.AGENT_REPORTED }
        assertEquals(2, agent.size)
        assertTrue(agent.all { it.finding.length <= FreeTextBounds.Field.AGENT_FINDING.maxChars })
        assertEquals(
            listOf("output:AGENT_FINDING"),
            withFindings.securityFindings.filter { it.kind == SecurityFindingKind.FREE_TEXT_TRUNCATED }.map { it.source },
        )
    }

    @Test
    fun `given too many agent findings when assembled then the excess is dropped with one truncation finding`() {
        val many = List(FreeTextBounds.Collection.AGENT_FINDINGS.maxItems + 3) { "f$it" }
        val report = ReportAssembler.assemble(input(listOf(reviewCall(failing()), revalidateCall()), agentFindings = many))

        assertEquals(FreeTextBounds.Collection.AGENT_FINDINGS.maxItems, reasons(report).count { it == ReportAssembler.AGENT_REPORTED })
        assertEquals(1, report.securityFindings.count { it.source == "output:AGENT_FINDINGS" })
    }

    @Test
    fun `given an overlong stem and change text when assembled then each truncation is one security finding`() {
        val longStem = changed.copy(stem = "s".repeat(FreeTextBounds.Field.STEM.maxChars + 1))
        val longChange = QuestionChange("stem", "w".repeat(FreeTextBounds.Field.CHANGE_WHAT.maxChars + 1), "ok")
        val report = ReportAssembler.assemble(
            input(listOf(reviewCall(failing()), revalidateCall(longStem)), changes = listOf(longChange)),
        )

        assertEquals(FreeTextBounds.Field.STEM.maxChars, report.proposal!!.question.stem.length)
        assertEquals(
            listOf("output:STEM", "output:CHANGE_WHAT"),
            report.securityFindings.map { it.source },
        )
        assertTrue(report.securityFindings.all { it.kind == SecurityFindingKind.FREE_TEXT_TRUNCATED })
    }

    @Test
    fun `given an overlong change target when assembled then it is bounded with one truncation finding`() {
        val longTarget = QuestionChange("t".repeat(FreeTextBounds.Field.CHANGE_TARGET.maxChars + 50), "what", "why")
        val report = ReportAssembler.assemble(
            input(listOf(reviewCall(failing()), revalidateCall()), changes = listOf(longTarget)),
        )

        assertEquals(FreeTextBounds.Field.CHANGE_TARGET.maxChars, report.changes.single().target.length)
        assertEquals(listOf("output:CHANGE_TARGET"), report.securityFindings.map { it.source })
    }

    @Test
    fun `given a structural rejection of the original when assembled then one finding per violation`() {
        val rejection = ok(
            ToolName.VALIDATE_QUESTION_STRUCTURE,
            ObservedToolBody.Structure(
                originalDigest,
                StructuralOutcome.Invalid(
                    listOf(
                        StructuralIssue(StructuralIssueCode.STEM_BLANK, "Stem must not be blank."),
                    ),
                ),
            ),
        )
        val report = ReportAssembler.assemble(input(listOf(rejection)))

        assertEquals(RepairVerdict.UNRESOLVED, report.verdict)
        assertNull(report.review)
        assertEquals(1, reasons(report).count { it == ReportAssembler.STRUCTURAL_VIOLATION })
    }

    @Test
    fun `given no review of the original when assembled then it is unresolved with a finding`() {
        val report = ReportAssembler.assemble(input(emptyList()))

        assertEquals(RepairVerdict.UNRESOLVED, report.verdict)
        assertEquals(listOf(ReportAssembler.NOT_REVIEWED), reasons(report))
    }

    @Test
    fun `given a failed tool call when assembled then the verdict is never repaired`() {
        val denied = ObservedCall(ToolResult.Denied(ToolName.FETCH_REFERENCE_CHUNK), null)
        val report = ReportAssembler.assemble(input(listOf(reviewCall(failing()), denied, revalidateCall())))

        assertEquals(RepairVerdict.UNRESOLVED, report.verdict)
        assertNotNull(report.proposal)
    }
}
