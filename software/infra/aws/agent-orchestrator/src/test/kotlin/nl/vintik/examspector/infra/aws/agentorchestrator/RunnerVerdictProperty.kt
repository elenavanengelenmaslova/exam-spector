package nl.vintik.examspector.infra.aws.agentorchestrator

import kotlinx.coroutines.runBlocking
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.Tag
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.FinalVerdictPolicy
import nl.vintik.examspector.agent.application.decision.ObservedCall
import nl.vintik.examspector.agent.application.decision.ObservedRun
import nl.vintik.examspector.agent.application.decision.ObservedToolBody
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.agent.application.decision.ToolPayload
import nl.vintik.examspector.agent.application.decision.ToolResult
import nl.vintik.examspector.agent.application.decision.VerdictInput
import nl.vintik.examspector.agent.application.decision.VerdictOutcome
import nl.vintik.examspector.agent.application.decision.QuestionDiffer
import nl.vintik.examspector.agent.application.port.AgentPort
import nl.vintik.examspector.agent.application.port.AgentRequest
import nl.vintik.examspector.agent.application.port.AgentSession
import nl.vintik.examspector.agent.application.port.AgentTranscript
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.InspectionSnapshot
import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.application.port.RepairStorePort
import nl.vintik.examspector.agent.application.port.StopReason
import nl.vintik.examspector.agent.application.port.StoredInspection
import nl.vintik.examspector.agent.application.port.ToolCallRecord
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.InspectionReport
import nl.vintik.examspector.agent.domain.model.ProposalId
import nl.vintik.examspector.agent.domain.model.ProposedOption
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.agent.domain.model.RepairProposal
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralIssue
import nl.vintik.examspector.agent.domain.model.StructuralIssueCode
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Feature: investigative-review-and-repair, Property 20: The runner verdict equals the policy verdict.
 *
 * For any observed results, original and limit, the verdict the real `InspectionRunner` stores equals
 * `FinalVerdictPolicy.decide` over the same inputs (computed here independently from the observed run),
 * and the fake store sees only reads (`load`) and conditional updates on the META key (`markRunning`,
 * one `complete`): no `create`, no `fail`, no other write.
 *
 * No AWS, no model: a fake agent returns a canned observed run; fake store.
 *
 * **Validates: Requirements 8.5, 12.1, 12.3, 12.4, 12.5, 12.6, 12.7, 12.8, 12.9**
 */
@Tag("Property 20")
class RunnerVerdictProperty {

    private val id = InspectionId("0123456789abcdef0123456789abcdef0123456789abcdef")

    private val question = inspectionJson.decodeFromString<InspectionRequest>(
        """{"stem":"S","format":"SINGLE_ANSWER",
           "options":[{"id":"a","text":"A","isCorrect":true},{"id":"b","text":"B","isCorrect":false}]}""",
    ).let { (InspectionRequestValidator.validate(it) as InspectionValidation.Valid).question }

    private val original get() = question

    /** A generated call, kept as plain data so jqwik can shrink and print it. */
    sealed interface Spec {
        data class Review(val verdict: Verdict) : Spec
        data class Revalidate(val stem: String, val invalid: Boolean, val reviewVerdict: Verdict) : Spec
        data class Fetch(val chunk: String) : Spec
        data class Failed(val tool: ToolName, val reason: FailureReason) : Spec
        data class Denied(val tool: ToolName) : Spec
    }

    data class Scenario(val specs: List<Any>, val maxAttempts: Int)

    @Provide
    fun verdicts(): Arbitrary<Verdict> =
        Arbitraries.of(Verdict.PASS, Verdict.CONCERNS, Verdict.FAIL, Verdict.APPROPRIATE, Verdict.TOO_EASY)

    @Provide
    fun specs(): Arbitrary<Any> = Arbitraries.oneOf(
        verdicts().map<Any> { Spec.Review(it) },
        Combinators.combine(
            Arbitraries.of("S", "S2", "Better stem", "Another stem"),
            Arbitraries.of(true, false),
            verdicts(),
        ).`as` { s, i, v -> Spec.Revalidate(s, i, v) as Any },
        Arbitraries.of("c-1", "c-2", "c-3").map<Any> { Spec.Fetch(it) },
        Combinators.combine(Arbitraries.of(*ToolName.values()), Arbitraries.of(*FailureReason.values()))
            .`as` { t, r -> Spec.Failed(t, r) as Any },
        Arbitraries.of(*ToolName.values()).map<Any> { Spec.Denied(it) },
    )

    @Provide
    fun scenarios(): Arbitrary<Scenario> = Combinators.combine(
        specs().list().ofMaxSize(8),
        Arbitraries.integers().between(0, 4),
    ).`as` { specs, limit -> Scenario(specs, limit) }

    @Property(tries = 300)
    fun `stored verdict equals the policy verdict and the store sees only reads and META updates`(
        @ForAll("scenarios") scenario: Scenario,
    ) {
        val calls = scenario.specs.map { observe(it as Spec) }
        val run = ObservedRun(calls)
        val store = RecordingStore()
        val agent = object : AgentPort {
            override suspend fun run(session: AgentSession, request: AgentRequest) = AgentTranscript(
                calls.map { ToolCallRecord(it.result.tool, it.result) },
                StopReason.END_TURN,
                observedRun = run,
            )
        }
        val runner = InspectionRunner(
            store,
            agent,
            AgentRequestBuilder(HarnessConfig("arn:harness", "ep", 5, 100, 60)),
            SessionIdGenerator(),
            RepairBudgetConfig(scenario.maxAttempts),
        ) { true }

        val outcome = runBlocking { runner.run(id) }

        assertEquals(RunOutcome.COMPLETED, outcome)
        val expected = expectedVerdict(run, scenario.maxAttempts)
        assertNotNull(store.completed)
        assertEquals(expected.verdict, store.completed!!.verdict)
        assertNotNull(store.completedReport)
        assertEquals(expected.verdict, store.completedReport!!.verdict)
        assertNull(store.failedWith)
        // Reads and conditional META updates only: load, one markRunning, one complete; never create or fail.
        assertEquals(listOf("load", "running", "complete"), store.events)
        assertTrue(store.events.all { it in ALLOWED_OPERATIONS })
    }

    /** The oracle: `FinalVerdictPolicy.decide` over the same observed inputs, built without the assembler. */
    private fun expectedVerdict(run: ObservedRun, maxAttempts: Int): VerdictOutcome {
        var admitted = 0
        var latest: ObservedToolBody.Revalidation? = null
        for (call in run.calls) {
            if (call.result.tool != ToolName.REVALIDATE_CORRECTED_QUESTION) continue
            if (admitted >= maxAttempts) break
            admitted++
            (call.body as? ObservedToolBody.Revalidation)?.let { latest = it }
        }
        val proposal = latest?.let {
            RepairProposal(
                ProposalId.generate(),
                it.proposal,
                QuestionDiffer.diff(original, it.proposal),
                emptyList(),
                it.revalidation,
            )
        }
        return FinalVerdictPolicy.decide(
            VerdictInput(
                toolResults = run.toolResults,
                review = run.reviewOutcomeFor(QuestionDigest.of(original)),
                latestProposal = proposal,
                original = original,
                attemptsMade = run.attempts,
                maxAttempts = maxAttempts,
            ),
        )
    }

    private fun report(verdict: Verdict) = ReviewReport(
        listOf(
            Assessment(
                ReviewDimension.FACTUAL_CORRECTNESS,
                verdict,
                "x",
                evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE,
            ),
        ),
    )

    private fun observe(spec: Spec): ObservedCall = when (spec) {
        is Spec.Review -> ObservedCall(
            ToolResult.Succeeded(ToolName.REVIEW_QUESTION, ToolPayload.Opaque),
            ObservedToolBody.Review(QuestionDigest.of(original), ReviewOutcome.Reviewed(report(spec.verdict))),
        )
        is Spec.Revalidate -> ObservedCall(
            ToolResult.Succeeded(ToolName.REVALIDATE_CORRECTED_QUESTION, ToolPayload.Opaque),
            ObservedToolBody.Revalidation(
                ProposedQuestion(
                    spec.stem,
                    listOf(ProposedOption("a", "A", true, "x"), ProposedOption("b", "B", false, "y")),
                    QuestionFormat.MULTIPLE_CHOICE,
                ),
                RevalidationResult(
                    if (spec.invalid) {
                        StructuralOutcome.Invalid(listOf(StructuralIssue(StructuralIssueCode.STEM_BLANK, "m")))
                    } else {
                        StructuralOutcome.Valid
                    },
                    report(spec.reviewVerdict),
                    complete = true,
                ),
            ),
        )
        is Spec.Fetch -> ObservedCall(
            ToolResult.Succeeded(ToolName.FETCH_REFERENCE_CHUNK, ToolPayload.ReferenceChunkFetched(ChunkId(spec.chunk))),
            ObservedToolBody.Chunk(ChunkId(spec.chunk)),
        )
        is Spec.Failed -> ObservedCall(ToolResult.Failed(spec.tool, spec.reason), null)
        is Spec.Denied -> ObservedCall(ToolResult.Denied(spec.tool), null)
    }

    private inner class RecordingStore : RepairStorePort {
        val events = mutableListOf<String>()
        var completed: VerdictOutcome? = null
        var completedReport: InspectionReport? = null
        var failedWith: FailureReason? = null

        override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) {
            events += "create"
            error("the runner must never create an inspection")
        }

        override suspend fun snapshot(inspectionId: InspectionId): InspectionSnapshot? {
            events += "snapshot"
            return null
        }

        override suspend fun load(inspectionId: InspectionId): StoredInspection {
            events += "load"
            return StoredInspection(
                Inspection(inspectionId, question.copy(examContext = null), question.examContext),
                listOf(ChunkId("c-1")),
            )
        }

        override suspend fun markRunning(inspectionId: InspectionId) {
            events += "running"
        }

        override suspend fun complete(inspectionId: InspectionId, outcome: VerdictOutcome) {
            events += "complete-outcome"
            completed = outcome
        }

        override suspend fun complete(inspectionId: InspectionId, report: InspectionReport) {
            events += "complete"
            completedReport = report
            completed = VerdictOutcome(report.verdict, report.unresolvedFindings)
        }

        override suspend fun fail(inspectionId: InspectionId, reason: FailureReason) {
            events += "fail"
            failedWith = reason
        }
    }

    private companion object {
        /** Reads (`load`) and conditional updates on the META key (`markRunning`, `complete`). */
        val ALLOWED_OPERATIONS = setOf("load", "running", "complete")
    }
}
