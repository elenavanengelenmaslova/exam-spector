package nl.vintik.examspector.infra.aws.agentorchestrator

import kotlinx.coroutines.test.runTest
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.ObservedCall
import nl.vintik.examspector.agent.application.decision.ObservedRun
import nl.vintik.examspector.agent.application.decision.ObservedToolBody
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.agent.application.decision.ToolPayload
import nl.vintik.examspector.agent.application.decision.ToolResult
import nl.vintik.examspector.agent.application.decision.VerdictOutcome
import nl.vintik.examspector.agent.application.port.AgentPort
import nl.vintik.examspector.agent.application.port.AgentRequest
import nl.vintik.examspector.agent.application.port.AgentRevalidateArguments
import nl.vintik.examspector.agent.application.port.AgentSession
import nl.vintik.examspector.agent.application.port.AgentTranscript
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.InspectionSnapshot
import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.application.port.ReferenceChunkPort
import nl.vintik.examspector.agent.application.port.RepairStorePort
import nl.vintik.examspector.agent.application.port.ScreenItem
import nl.vintik.examspector.agent.application.port.ScreenSignal
import nl.vintik.examspector.agent.application.port.ScreenSignalKind
import nl.vintik.examspector.agent.application.port.ScreeningMode
import nl.vintik.examspector.agent.application.port.ScreeningPort
import nl.vintik.examspector.agent.application.port.StopReason
import nl.vintik.examspector.agent.application.port.StoredInspection
import nl.vintik.examspector.agent.application.port.ToolCallRecord
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.InspectionReport
import nl.vintik.examspector.agent.domain.model.ProposedOption
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.QuestionChange
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.agent.domain.model.RepairVerdict
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.SecurityFinding
import nl.vintik.examspector.agent.domain.model.SecurityFindingKind
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.ExamContext
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Task 9.2: screening wired into [InspectionRunner] (Req 18.3, 18.9, 18.11, 11.7). */
class InspectionRunnerScreeningTest {
    private val id = InspectionId("0123456789abcdef0123456789abcdef0123456789abcdef")
    private val secretStem = "SECRET-STEM-77"
    private val chunkText = "SECRET-CHUNK-88"

    private val question = inspectionJson.decodeFromString<InspectionRequest>(
        """{"stem":"$secretStem","format":"SINGLE_ANSWER",
           "options":[{"id":"a","text":"A","isCorrect":true},{"id":"b","text":"B","isCorrect":false}]}""",
    ).let { (InspectionRequestValidator.validate(it) as InspectionValidation.Valid).question }

    private val stored get() = StoredInspection(
        Inspection(id, question.copy(examContext = null), ExamContext(objective = "obj")),
        listOf(ChunkId("c-1"), ChunkId("c-2")),
    )

    private class Store(private val stored: StoredInspection) : RepairStorePort {
        var report: InspectionReport? = null
        var failed: FailureReason? = null
        override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) = error("not expected")
        override suspend fun snapshot(inspectionId: InspectionId): InspectionSnapshot? = null
        override suspend fun load(inspectionId: InspectionId) = stored
        override suspend fun markRunning(inspectionId: InspectionId) = Unit
        override suspend fun complete(inspectionId: InspectionId, outcome: VerdictOutcome) = Unit
        override suspend fun complete(inspectionId: InspectionId, report: InspectionReport) { this.report = report }
        override suspend fun fail(inspectionId: InspectionId, reason: FailureReason) { failed = reason }
    }

    private class Chunks(val failing: Boolean = false) : ReferenceChunkPort {
        override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) = Unit
        override suspend fun chunk(inspectionId: InspectionId, chunkId: ChunkId): ReferenceChunk? {
            check(!failing) { "store down" }
            return ReferenceChunk(chunkId, "SECRET-CHUNK-88 ${chunkId.value}")
        }
    }

    private class Agent(private val transcript: AgentTranscript, private val events: MutableList<String>) : AgentPort {
        var calls = 0
        override suspend fun run(session: AgentSession, request: AgentRequest): AgentTranscript {
            calls++
            events += "harness"
            return transcript
        }
    }

    private class Screen(
        private val events: MutableList<String>,
        private val inputSignals: (List<ScreenItem>) -> List<ScreenSignal> = { emptyList() },
        private val outputSignals: (List<ScreenItem>) -> List<ScreenSignal> = { emptyList() },
        private val failInputs: Boolean = false,
        private val failOutputs: Boolean = false,
    ) : ScreeningPort {
        val inputItems = mutableListOf<ScreenItem>()
        val outputItems = mutableListOf<ScreenItem>()
        var created = 0
        override suspend fun screenInputs(items: List<ScreenItem>): List<ScreenSignal> {
            events += "screenInputs"
            inputItems += items
            check(!failInputs) { "guardrail down" }
            return inputSignals(items)
        }
        override suspend fun screenOutputs(fields: List<ScreenItem>): List<ScreenSignal> {
            events += "screenOutputs"
            outputItems += fields
            check(!failOutputs) { "guardrail down" }
            return outputSignals(fields)
        }
    }

    private fun proposed(stem: String) = ProposedQuestion(
        stem,
        listOf(ProposedOption("a", "A", true, "x"), ProposedOption("b", "B", false, "y")),
        QuestionFormat.MULTIPLE_CHOICE,
    )
    private fun report(verdict: Verdict) = ReviewReport(
        listOf(Assessment(ReviewDimension.FACTUAL_CORRECTNESS, verdict, "x", evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE)),
    )
    private val reviewCall = ObservedCall(
        ToolResult.Succeeded(ToolName.REVIEW_QUESTION, ToolPayload.Opaque),
        ObservedToolBody.Review(QuestionDigest.of(question), ReviewOutcome.Reviewed(report(Verdict.FAIL))),
    )
    private val revalidateCall = ObservedCall(
        ToolResult.Succeeded(ToolName.REVALIDATE_CORRECTED_QUESTION, ToolPayload.Opaque),
        ObservedToolBody.Revalidation(
            proposed("Better?"),
            RevalidationResult(StructuralOutcome.Valid, report(Verdict.PASS), complete = true),
        ),
    )
    private val transcript get() = AgentTranscript(
        listOf(reviewCall, revalidateCall).map { ToolCallRecord(it.result.tool, it.result) },
        StopReason.END_TURN,
        observedRun = ObservedRun(listOf(reviewCall, revalidateCall)),
        revalidateArguments = listOf(AgentRevalidateArguments(changes = listOf(QuestionChange("stem", "reworded", "why")))),
    )

    private fun runner(
        store: RepairStorePort,
        agent: AgentPort,
        screen: ScreeningPort,
        mode: ScreeningMode,
        chunks: ReferenceChunkPort? = Chunks(),
        enabled: Boolean = true,
        onBuild: (InspectionId) -> Unit = {},
    ) = InspectionRunner(
        store,
        agent,
        AgentRequestBuilder(HarnessConfig("arn:harness", "ep", 5, 100, 60)),
        SessionIdGenerator(),
        RepairBudgetConfig(),
        chunks,
        mode,
        { built -> onBuild(built); screen },
    ) { enabled }

    private suspend fun runWith(
        mode: ScreeningMode,
        screen: (MutableList<String>) -> Screen,
        chunks: ReferenceChunkPort? = Chunks(),
    ): Triple<Store, Screen, List<String>> {
        val events = mutableListOf<String>()
        val store = Store(stored)
        val s = screen(events)
        runner(store, Agent(transcript, events), s, mode, chunks).run(id)
        return Triple(store, s, events)
    }

    @Test
    fun `inputs are screened before the harness, question parts and each chunk as separate labelled items`() = runTest {
        val (_, screen, events) = runWith(ScreeningMode.DETECT, { Screen(it) })

        assertEquals(listOf("screenInputs", "harness", "screenOutputs"), events)
        val labels = screen.inputItems.map { it.label }
        assertTrue("question:stem" in labels)
        assertTrue("question:option[0].text" in labels)
        assertTrue("context:objective" in labels)
        assertEquals(listOf("chunk:0", "chunk:1"), labels.filter { it.startsWith("chunk:") })
        assertTrue(screen.inputItems.first { it.label == "chunk:0" }.text.contains(chunkText))
    }

    @Test
    fun `a prompt-attack signal becomes a content-free finding and never changes the verdict or the proposal`() = runTest {
        val baseline = runWith(ScreeningMode.OFF, { Screen(it) }).first.report!!
        val (store, _, _) = runWith(
            ScreeningMode.ENFORCE,
            { Screen(it, inputSignals = { listOf(ScreenSignal(ScreenSignalKind.PROMPT_ATTACK, "chunk:1")) }) },
        )

        val report = store.report!!
        assertEquals(baseline.verdict, report.verdict)
        assertEquals(baseline.proposal?.copy(proposalId = report.proposal!!.proposalId), report.proposal)
        assertEquals(baseline.attempts, report.attempts)
        assertEquals(listOf(SecurityFinding(SecurityFindingKind.PROMPT_ATTACK_DETECTED, "chunk:1")), report.securityFindings)
        assertFalse(report.toString().contains(chunkText))
    }

    @Test
    fun `DETECT records a sensitive output finding and leaves the text`() = runTest {
        val (store, _, _) = runWith(
            ScreeningMode.DETECT,
            { Screen(it, outputSignals = { listOf(ScreenSignal(ScreenSignalKind.SENSITIVE_INFORMATION, "output:proposal.stem")) }) },
        )

        val report = store.report!!
        assertEquals("Better?", report.proposal!!.question.stem)
        assertTrue(SecurityFinding(SecurityFindingKind.SENSITIVE_OUTPUT_DETECTED, "output:proposal.stem") in report.securityFindings)
        assertEquals(RepairVerdict.REPAIRED, report.verdict)
    }

    @Test
    fun `ENFORCE replaces only the flagged field, records WITHHELD and keeps the verdict`() = runTest {
        val (store, _, _) = runWith(
            ScreeningMode.ENFORCE,
            { Screen(it, outputSignals = { listOf(ScreenSignal(ScreenSignalKind.SECRET_SHAPE, "output:change[0].what")) }) },
        )

        val report = store.report!!
        assertEquals("[withheld by output screening]", report.changes.single().what)
        assertEquals("why", report.changes.single().why)
        assertEquals("Better?", report.proposal!!.question.stem)
        assertTrue(SecurityFinding(SecurityFindingKind.SENSITIVE_OUTPUT_WITHHELD, "output:change[0].what") in report.securityFindings)
        assertEquals(RepairVerdict.REPAIRED, report.verdict)
    }

    @Test
    fun `output screening covers the free-text fields of the assembled report`() = runTest {
        val (_, screen, _) = runWith(ScreeningMode.DETECT, { Screen(it) })

        val labels = screen.outputItems.map { it.label }
        assertTrue("output:proposal.stem" in labels)
        assertTrue("output:change[0].what" in labels)
        assertTrue("output:change[0].why" in labels)
        assertTrue("output:change[0].target" in labels)
    }

    @Test
    fun `a failing guardrail yields SCREENING_UNAVAILABLE and the run is unaltered`() = runTest {
        val baseline = runWith(ScreeningMode.OFF, { Screen(it) }).first.report!!
        val (store, _, _) = runWith(ScreeningMode.DETECT, { Screen(it, failInputs = true, failOutputs = true) })

        val report = store.report!!
        assertNull(store.failed)
        assertEquals(baseline.verdict, report.verdict)
        assertEquals(baseline.proposal?.copy(proposalId = report.proposal!!.proposalId), report.proposal)
        assertTrue(report.securityFindings.all { it.kind == SecurityFindingKind.SCREENING_UNAVAILABLE })
        assertTrue(report.securityFindings.isNotEmpty())
    }

    @Test
    fun `an unreadable chunk does not fail the run`() = runTest {
        val (store, _, _) = runWith(ScreeningMode.DETECT, { Screen(it) }, chunks = Chunks(failing = true))

        assertNull(store.failed)
        assertEquals(RepairVerdict.REPAIRED, store.report!!.verdict)
        assertTrue(store.report!!.securityFindings.any { it.kind == SecurityFindingKind.SCREENING_UNAVAILABLE })
    }

    @Test
    fun `mode OFF makes zero screening calls and builds no screening adapter`() = runTest {
        val events = mutableListOf<String>()
        val screen = Screen(events)
        var built = 0
        runner(Store(stored), Agent(transcript, events), screen, ScreeningMode.OFF, onBuild = { built++ }).run(id)

        assertEquals(listOf("harness"), events)
        assertEquals(0, built)
    }

    @Test
    fun `kill switch off makes zero screening calls and builds no screening adapter`() = runTest {
        val events = mutableListOf<String>()
        val screen = Screen(events)
        var built = 0
        val store = Store(stored)
        runner(store, Agent(transcript, events), screen, ScreeningMode.ENFORCE, enabled = false, onBuild = { built++ }).run(id)

        assertTrue(events.isEmpty())
        assertEquals(0, built)
    }

    @Test
    fun `the screening adapter is built per inspection with that inspection id`() = runTest {
        val ids = mutableListOf<InspectionId>()
        val events = mutableListOf<String>()
        runner(Store(stored), Agent(transcript, events), Screen(events), ScreeningMode.DETECT, onBuild = { ids += it }).run(id)

        assertEquals(listOf(id), ids)
    }
}
