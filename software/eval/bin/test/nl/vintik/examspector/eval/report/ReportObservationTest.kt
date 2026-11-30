package nl.vintik.examspector.eval.report

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import nl.vintik.examspector.eval.harness.CollectedRun
import nl.vintik.examspector.eval.harness.EvaluationResult
import nl.vintik.examspector.eval.harness.InspectionStatus
import nl.vintik.examspector.eval.harness.Submission
import nl.vintik.examspector.eval.scenario.ScenarioFixtureLoader
import nl.vintik.examspector.eval.verdict.ScenarioOutcomeEvaluator
import nl.vintik.examspector.eval.verdict.toOutcomeInput
import java.io.File
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The per-repeat observation fields and versions (task 17.6) as they reach JSON and Markdown. Local, no AWS. */
class ReportObservationTest {
    private val scn001 = ScenarioFixtureLoader.loadAll().scenarios.single { it.id == "SCN-001" }
    private val spans: List<JsonElement> =
        (Json.parseToJsonElement(checkNotNull(javaClass.getResource("/live-spans/scn-001-repaired.json")).readText()) as JsonArray).toList()
    private val inspection = Json.parseToJsonElement(
        """{"inspectionId":"i","status":"COMPLETED","report":{"verdict":"UNRESOLVED","attempts":1,
            "review":{"assessments":[{"dimension":"FACTUAL_CORRECTNESS","verdict":"FAIL"},{"dimension":"NOT_A_DIMENSION","verdict":"PASS"}]},
            "proposal":{"revalidation":{"review":{"assessments":[{"dimension":"FACTUAL_CORRECTNESS","verdict":"PASS"}]}}}}}""",
    )
    private val judgeQuotingTheQuestion = EvaluationResult("Builtin.Correctness", "Correct", 1.0, "The answer EBS for 'Which AWS service provides object storage?' is ...")
    private val judgeClean = EvaluationResult("Builtin.Helpfulness", "Helpful", 0.8, "The response addresses the request.")
    private val codeBased = EvaluationResult("ReviewPerformed", "PASS", 1.0, "review_question ran on the original before any repair.")

    private fun document(redaction: RedactionCheck?): ReportDocument {
        val run = CollectedRun(
            submission = Submission("r", scn001, 1), inspectionId = "i", finalStatus = InspectionStatus.COMPLETED, report = inspection,
            sessionId = "s", spans = spans, evaluations = listOf(codeBased, judgeQuotingTheQuestion, judgeClean), failure = null, statusPolls = 1,
        )
        val outcome = ScenarioOutcomeEvaluator.evaluate(scn001, listOf(run.toOutcomeInput()), expectedRepeats = 1)
        val root = checkNotNull(ArtefactVersions.repoRoot())
        return ReportBuilder.build(
            ReportInput(
                runId = "obs-test", generatedAt = Instant.EPOCH, repeats = 1, outcomes = listOf(outcome),
                harnessVersion = "3", policyVersion = ArtefactVersions.policies(root), promptVersion = ArtefactVersions.prompt(root),
                explanationRedaction = redaction,
            ),
        )
    }

    private val redaction = RedactionCheck(RedactionFingerprints().withScenarios(listOf(scn001)))

    @Test
    fun `each repeat carries verdicts, attempts, trajectory, counts and first-pass versus after-correction`() {
        val r = document(redaction).scenarios.single().repeats.single()
        assertEquals("REPAIRED", r.expectedVerdict.value)
        assertEquals("UNRESOLVED", r.actualVerdict.value)
        assertEquals(1.0, r.correctionAttempts.value)
        assertEquals(
            listOf(ReportTool.VALIDATE_QUESTION_STRUCTURE, ReportTool.REVIEW_QUESTION, ReportTool.FETCH_REFERENCE_CHUNK, ReportTool.REVALIDATE_CORRECTED_QUESTION),
            r.toolTrajectory.map { it.tool },
        )
        assertEquals(4, r.toolCalls.total)
        assertEquals(0, r.toolCalls.unauthorizedExecuted)
        assertEquals(ReportTextStatus.UNAVAILABLE, r.toolCalls.policyDecisions.status, "policy decisions are never inferred from spans")
        assertEquals(listOf("FACTUAL_CORRECTNESS"), r.dimensions.map { it.dimension }, "unknown dimension names are dropped")
        assertEquals("FAIL", r.dimensions.single().firstPass.value)
        assertEquals("PASS", r.dimensions.single().afterCorrection.value)
    }

    @Test
    fun `a judge explanation that quotes the question is withheld, a clean one and a code-based one are kept`() {
        val byId = document(redaction).scenarios.single().repeats.single().evaluatorResults.associateBy { it.evaluatorId }
        assertEquals(ReportTextStatus.UNAVAILABLE, byId.getValue("Builtin.Correctness").explanation.status)
        assertEquals(ReportTextStatus.PRESENT, byId.getValue("Builtin.Helpfulness").explanation.status)
        assertEquals(ReportTextStatus.PRESENT, byId.getValue("ReviewPerformed").explanation.status)
        // Without a redaction check, every judge explanation is withheld.
        val unchecked = document(null).scenarios.single().repeats.single().evaluatorResults.associateBy { it.evaluatorId }
        assertEquals(ReportTextStatus.UNAVAILABLE, unchecked.getValue("Builtin.Helpfulness").explanation.status)
    }

    @Test
    fun `versions are fingerprints, and the rendered report passes the redaction gate`() {
        val d = document(redaction)
        assertTrue(d.metadata.promptVersion.value!!.matches(Regex("prompt-[0-9a-f]{12}")))
        assertTrue(d.metadata.policyVersion.value!!.matches(Regex("policies-7-[0-9a-f]{12}")), d.metadata.policyVersion.toString())
        val json = ReportJson.encode(d)
        val markdown = ReportMarkdown.render(d)
        redaction.assertRedacted(json)
        redaction.assertRedacted(markdown)
        assertTrue("[SCN-001](#scenario-scn-001)" in markdown)
        assertTrue("### Scenario SCN-001" in markdown)
        assertTrue("VALIDATE_QUESTION_STRUCTURE (SUCCEEDED) -> REVIEW_QUESTION (SUCCEEDED)" in markdown)
    }

    @Test
    fun `fingerprints change when the prompt changes and are unavailable when the file is missing`() {
        val tmp = kotlin.io.path.createTempDirectory("artefact-versions").toFile()
        try {
            assertEquals(null, ArtefactVersions.prompt(tmp))
            assertEquals(null, ArtefactVersions.policies(tmp))
            val prompt = File(tmp, "deployment/aws/sam/agent/system-prompt.md").apply { parentFile.mkdirs(); writeText("a") }
            val first = ArtefactVersions.prompt(tmp)
            prompt.writeText("b")
            assertTrue(first != ArtefactVersions.prompt(tmp))
        } finally {
            tmp.deleteRecursively()
        }
    }
}
