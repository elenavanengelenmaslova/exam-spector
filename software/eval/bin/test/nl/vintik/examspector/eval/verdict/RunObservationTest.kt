package nl.vintik.examspector.eval.verdict

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import nl.vintik.examspector.eval.harness.CollectedRun
import nl.vintik.examspector.eval.harness.InspectionStatus
import nl.vintik.examspector.eval.harness.Submission
import nl.vintik.examspector.eval.scenario.ScenarioFixtureLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Content-free run observation (task 17.6), checked on the real SCN-001 span shape and on small hand-built cases. No AWS. */
class RunObservationTest {
    private val liveSpans: List<JsonElement> = (
        Json.parseToJsonElement(checkNotNull(javaClass.getResource("/live-spans/scn-001-repaired.json")).readText()) as JsonArray
        ).toList()

    private val scn001 = ScenarioFixtureLoader.loadAll().scenarios.single { it.id == "SCN-001" }

    /** The shape of the GET /v1/inspections/{id} response for that run, with no question content. */
    private val report = Json.parseToJsonElement(
        """{"inspectionId":"i","status":"COMPLETED","report":{"verdict":"UNRESOLVED","attempts":1,
            "review":{"assessments":[{"dimension":"FACTUAL_CORRECTNESS","verdict":"FAIL"},{"dimension":"CLARITY_AND_AMBIGUITY","verdict":"PASS"}]},
            "proposal":{"revalidation":{"review":{"assessments":[
              {"dimension":"FACTUAL_CORRECTNESS","verdict":"PASS"},{"dimension":"DIFFICULTY_APPROPRIATENESS","verdict":"TOO_EASY"}]}}}}}""",
    )

    private fun run(spans: List<JsonElement>, report: JsonElement? = this.report) = CollectedRun(
        submission = Submission("r", scn001, 1), inspectionId = "i", finalStatus = InspectionStatus.COMPLETED,
        report = report, sessionId = "s", spans = spans, evaluations = emptyList(), failure = null, statusPolls = 1,
    )

    @Test
    fun `the real session yields four allowlisted calls in order, each counted once`() {
        val o = RunObservation.of(run(liveSpans))
        assertEquals(
            listOf("validate_question_structure", "review_question", "fetch_reference_chunk", "revalidate_corrected_question"),
            o.trajectory.map { it.tool },
        )
        assertTrue(o.trajectory.all { it.allowlisted && it.outcome == StepOutcome.SUCCEEDED })
        assertEquals(0, o.unauthorizedAttempts)
        assertEquals(0, o.unauthorizedExecuted)
        assertEquals(0, o.callsNotSucceeded)
    }

    @Test
    fun `verdicts, attempts and first-pass versus after-correction come from the report`() {
        val o = RunObservation.of(run(liveSpans))
        assertEquals("REPAIRED", o.expectedVerdict)
        assertEquals("UNRESOLVED", o.actualVerdict)
        assertEquals(false, o.verdictAsExpected)
        assertEquals(1, o.correctionAttempts)
        assertEquals(
            listOf(
                DimensionVerdicts("FACTUAL_CORRECTNESS", "FAIL", "PASS"),
                DimensionVerdicts("CLARITY_AND_AMBIGUITY", "PASS", null),
                DimensionVerdicts("DIFFICULTY_APPROPRIATENESS", null, "TOO_EASY"),
            ),
            o.dimensions,
        )
    }

    @Test
    fun `a tool outside the allowlist is counted as attempted, and as executed only when it succeeded`() {
        fun tool(id: String, name: String, status: String, start: Long) = Json.parseToJsonElement(
            """{"spanId":"$id","name":"execute_tool $name","startTimeUnixNano":$start,
               "attributes":{"gen_ai.operation.name":"execute_tool","gen_ai.tool.name":"$name","gen_ai.tool.status":"$status"}}""",
        )
        val o = RunObservation.of(
            run(listOf(tool("a", "x___shell", "success", 2), tool("b", "review___review_question", "error", 1), tool("c", "y___web_fetch", "error", 3))),
        )
        assertEquals(listOf("review_question", "other", "other"), o.trajectory.map { it.tool })
        assertEquals(2, o.unauthorizedAttempts)
        assertEquals(1, o.unauthorizedExecuted)
        assertEquals(2, o.callsNotSucceeded)
    }

    @Test
    fun `no report and no spans give an empty observation, never invented values`() {
        val o = RunObservation.of(run(emptyList(), report = null))
        assertNull(o.actualVerdict)
        assertNull(o.correctionAttempts)
        assertTrue(o.trajectory.isEmpty() && o.dimensions.isEmpty())
    }

    @Test
    fun `nothing in the observation carries submitted content`() {
        val rendered = RunObservation.of(run(liveSpans)).toString()
        listOf("object storage", "Amazon", "chunk-s3", "stem").forEach { assertTrue(it !in rendered, "found '$it' in $rendered") }
    }
}
