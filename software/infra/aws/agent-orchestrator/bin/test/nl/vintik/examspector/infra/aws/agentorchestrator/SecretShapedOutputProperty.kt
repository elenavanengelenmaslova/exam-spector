package nl.vintik.examspector.infra.aws.agentorchestrator

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.Tag
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.ObservedCall
import nl.vintik.examspector.agent.application.decision.ObservedRun
import nl.vintik.examspector.agent.application.decision.ObservedToolBody
import nl.vintik.examspector.agent.application.decision.SecretShapeDetector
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
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.SecurityFindingKind
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Feature: investigative-review-and-repair, Property 25: The response carries no secret-shaped or foreign value.
 *
 * For any agent-authored free text embedding an ARN, a 12-digit account id, an AWS access-key shape or a foreign
 * inspection id, the real `InspectionRunner` + `RunScreening` produce:
 *  - DETECT: one `SENSITIVE_OUTPUT_DETECTED` finding per offending field, text untouched, verdict unchanged;
 *  - ENFORCE: every offending field replaced by the withheld marker, one `SENSITIVE_OUTPUT_WITHHELD` finding per
 *    field, none of the injected values left in the serialized report, verdict unchanged.
 *
 * The screening port is a fake that applies the real Kotlin `SecretShapeDetector` (no AWS, no model).
 *
 * **Validates: Requirements 18.4, 18.5, 18.9, 18.11**
 */
@Tag("Property 25")
class SecretShapedOutputProperty {
    private val id = InspectionId("0123456789abcdef0123456789abcdef0123456789abcdef")
    private val question = inspectionJson.decodeFromString<InspectionRequest>(
        """{"stem":"S","format":"SINGLE_ANSWER",
           "options":[{"id":"a","text":"A","isCorrect":true},{"id":"b","text":"B","isCorrect":false}]}""",
    ).let { (InspectionRequestValidator.validate(it) as InspectionValidation.Valid).question }

    /** Which free-text carriers hold a sensitive value; at least one is set. */
    data class Scenario(val stem: String?, val explanation: String?, val what: String?, val why: String?) {
        val injected: Map<String, String> = listOfNotNull(
            stem?.let { "output:proposal.stem" to it },
            explanation?.let { "output:proposal.option[0].explanation" to it },
            what?.let { "output:change[0].what" to it },
            why?.let { "output:change[0].why" to it },
        ).toMap()
    }

    @Provide
    fun sensitiveValues(): Arbitrary<String> {
        val hex = Arbitraries.strings().withCharRange('0', '9').withCharRange('a', 'f')
        return Arbitraries.oneOf(
            Arbitraries.strings().alpha().ofMinLength(3).ofMaxLength(10)
                .map { "arn:aws:iam::123456789012:role/$it" },
            Arbitraries.strings().numeric().ofLength(12),
            Arbitraries.strings().withCharRange('A', 'Z').withCharRange('0', '9').ofLength(16)
                .map { "AKIA$it" },
            hex.ofLength(32),
        )
    }

    @Provide
    fun embedded(): Arbitrary<String> = Combinators.combine(
        Arbitraries.of("Reword", "the", "stem", "because", "clarity"),
        sensitiveValues(),
        Arbitraries.of("is", "needed", "here", "today"),
    ).`as` { a, v, b -> "$a $v $b" }

    @Provide
    fun scenarios(): Arbitrary<Scenario> {
        val maybe = embedded().injectNull(0.5)
        return Combinators.combine(maybe, maybe, maybe, maybe).`as` { s, e, w, y -> Scenario(s, e, w, y) }
            .filter { it.injected.isNotEmpty() }
    }

    @Property(tries = 150)
    fun `DETECT flags each offending field and ENFORCE withholds it, verdict unchanged`(
        @ForAll("scenarios") scenario: Scenario,
    ) {
        val baseline = runInspection(scenario, ScreeningMode.OFF)
        val detect = runInspection(scenario, ScreeningMode.DETECT)
        val enforce = runInspection(scenario, ScreeningMode.ENFORCE)
        val detector = SecretShapeDetector(id.value)

        // Verdict neutral in both modes.
        assertEquals(baseline.verdict, detect.verdict)
        assertEquals(baseline.verdict, enforce.verdict)

        // DETECT: text untouched; exactly one DETECTED finding per offending field.
        val offending = offendingLabels(baseline, detector)
        assertTrue(offending.containsAll(scenario.injected.keys), "every injected field must be flagged")
        val detected = detect.securityFindings.filter { it.kind == SecurityFindingKind.SENSITIVE_OUTPUT_DETECTED }
        assertEquals(offending, detected.map { it.source }.toSet())
        assertEquals(detected.size, detected.map { it.source }.distinct().size, "one finding per field")
        assertTrue(detect.securityFindings.none { it.kind == SecurityFindingKind.SENSITIVE_OUTPUT_WITHHELD })
        assertEquals(baseline.proposal?.question, detect.proposal?.question)
        assertEquals(baseline.changes, detect.changes)

        // ENFORCE: flagged fields replaced, none of the injected values remain anywhere in the serialized report.
        val withheld = enforce.securityFindings.filter { it.kind == SecurityFindingKind.SENSITIVE_OUTPUT_WITHHELD }
        assertEquals(offending, withheld.map { it.source }.toSet())
        assertTrue(enforce.securityFindings.none { it.kind == SecurityFindingKind.SENSITIVE_OUTPUT_DETECTED })
        enforce.mapFreeText { label, text ->
            if (label in offending) assertEquals(WITHHELD_TEXT, text)
            assertTrue(detector.detect(text).isEmpty(), "no secret-shaped value left in $label")
            text
        }
        val serialized = inspectionJson.encodeToString(enforce)
        scenario.injected.values.forEach { assertFalse(serialized.contains(it), "injected value left in report") }
    }

    private fun offendingLabels(report: InspectionReport, detector: SecretShapeDetector): Set<String> {
        val labels = mutableSetOf<String>()
        report.mapFreeText { label, text -> text.also { if (detector.detect(it).isNotEmpty()) labels += label } }
        return labels
    }

    private fun runInspection(scenario: Scenario, mode: ScreeningMode): InspectionReport {
        val store = Store()
        val reviewReport = ReviewReport(
            listOf(Assessment(ReviewDimension.FACTUAL_CORRECTNESS, Verdict.PASS, "x", evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE)),
        )
        val proposed = ProposedQuestion(
            scenario.stem ?: "Better?",
            listOf(
                ProposedOption("a", "A", true, scenario.explanation ?: "x"),
                ProposedOption("b", "B", false, "y"),
            ),
            QuestionFormat.MULTIPLE_CHOICE,
        )
        val reviewCall = ObservedCall(
            ToolResult.Succeeded(ToolName.REVIEW_QUESTION, ToolPayload.Opaque),
            ObservedToolBody.Review(
                QuestionDigest.of(question),
                ReviewOutcome.Reviewed(
                    ReviewReport(
                        listOf(Assessment(ReviewDimension.FACTUAL_CORRECTNESS, Verdict.FAIL, "x", evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE)),
                    ),
                ),
            ),
        )
        val revalidateCall = ObservedCall(
            ToolResult.Succeeded(ToolName.REVALIDATE_CORRECTED_QUESTION, ToolPayload.Opaque),
            ObservedToolBody.Revalidation(proposed, RevalidationResult(StructuralOutcome.Valid, reviewReport, complete = true)),
        )
        val calls = listOf(reviewCall, revalidateCall)
        val transcript = AgentTranscript(
            calls.map { ToolCallRecord(it.result.tool, it.result) },
            StopReason.END_TURN,
            observedRun = ObservedRun(calls),
            revalidateArguments = listOf(
                AgentRevalidateArguments(changes = listOf(QuestionChange("stem", scenario.what ?: "reworded", scenario.why ?: "why"))),
            ),
        )
        val agent = object : AgentPort {
            override suspend fun run(session: AgentSession, request: AgentRequest) = transcript
        }
        val detector = SecretShapeDetector(id.value)
        val screen = object : ScreeningPort {
            override suspend fun screenInputs(items: List<ScreenItem>): List<ScreenSignal> = emptyList()
            override suspend fun screenOutputs(fields: List<ScreenItem>): List<ScreenSignal> =
                fields.filter { detector.detect(it.text).isNotEmpty() }
                    .map { ScreenSignal(ScreenSignalKind.SECRET_SHAPE, it.label) }
        }
        val runner = InspectionRunner(
            store,
            agent,
            AgentRequestBuilder(HarnessConfig("arn:harness", "ep", 5, 100, 60)),
            SessionIdGenerator(),
            RepairBudgetConfig(),
            null,
            mode,
            { _ -> screen },
        ) { true }
        runBlocking { runner.run(id) }
        assertNotNull(store.report)
        return store.report!!
    }

    private inner class Store : RepairStorePort {
        var report: InspectionReport? = null
        override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) = error("not expected")
        override suspend fun snapshot(inspectionId: InspectionId): InspectionSnapshot? = null
        override suspend fun load(inspectionId: InspectionId) = StoredInspection(
            Inspection(inspectionId, question.copy(examContext = null), question.examContext),
            listOf(ChunkId("c-1")),
        )
        override suspend fun markRunning(inspectionId: InspectionId) = Unit
        override suspend fun complete(inspectionId: InspectionId, outcome: VerdictOutcome) = Unit
        override suspend fun complete(inspectionId: InspectionId, report: InspectionReport) {
            this.report = report
        }
        override suspend fun fail(inspectionId: InspectionId, reason: FailureReason) = error("run must not fail")
    }
}
