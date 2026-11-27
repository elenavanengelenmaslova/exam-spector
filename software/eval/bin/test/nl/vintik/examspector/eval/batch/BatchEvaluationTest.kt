package nl.vintik.examspector.eval.batch

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nl.vintik.examspector.agent.domain.model.RepairVerdict
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.cost.CostRole
import nl.vintik.examspector.eval.cost.Figure
import nl.vintik.examspector.eval.scenario.ScenarioTool
import nl.vintik.examspector.eval.scenario.SemanticAssertion
import nl.vintik.examspector.eval.scenario.ToolAccess
import nl.vintik.examspector.eval.testScenario
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BatchEvaluationTest {
    private val scenario = testScenario("SCN-1").copy(
        expectedBehaviour = "Repairs the question",
        expectedVerdict = RepairVerdict.REPAIRED,
        toolAccess = ToolAccess(
            allowed = listOf(ScenarioTool.review_question, ScenarioTool.revalidate_corrected_question),
            required = listOf(ScenarioTool.review_question, ScenarioTool.revalidate_corrected_question),
        ),
        semanticAssertions = listOf(SemanticAssertion("s1", "The distractors are plausible")),
    )
    private val token = "a".repeat(40)
    private val source = BatchDataSource("ExamSpector.DEFAULT", logGroupNames = listOf("/aws/bedrock-agentcore/runtimes/x"))

    private fun spec(vararg ids: String = arrayOf("sess-1")) = BatchJobSpec(
        name = "suite_run1",
        evaluatorIds = listOf("Builtin.GoalSuccessRate", "Builtin.TrajectoryAnyOrderMatch"),
        dataSource = source,
        sessions = ids.map { BatchGroundTruthMapper.map(BatchSessionInput(scenario, 1, it)) },
        clientToken = token,
    )

    private fun clean(sessions: Int) = BatchSnapshot(
        BatchStatus.COMPLETED,
        BatchSessionCounts(sessions, sessions, 0, 0, 0),
        listOf(
            BatchEvaluatorSummary("Builtin.GoalSuccessRate", null, 0.8, sessions, 0),
            BatchEvaluatorSummary("Builtin.TrajectoryAnyOrderMatch", null, 1.0, sessions, 0),
        ),
    )

    private class FakePort(
        private val snapshots: List<BatchSnapshot>,
        private val failStart: Boolean = false,
        private val failGet: Boolean = false,
    ) : BatchEvaluationPort {
        var polls = 0
        var starts = 0
        override suspend fun start(spec: BatchJobSpec): BatchHandle {
            starts++
            if (failStart) error("boom")
            return BatchHandle("job-1234567890")
        }

        override suspend fun get(handle: BatchHandle): BatchSnapshot {
            if (failGet) error("boom")
            return snapshots[minOf(polls++, snapshots.lastIndex)]
        }
    }

    private fun runner(port: FakePort, ledger: CostLedger? = null, attempts: Int = 3) =
        BatchEvaluationRunner(port, BatchPollPolicy(attempts, 0), ledger) { }

    @Test
    fun `mapper builds assertions trajectory and verdict turn but not deterministic assertions`() {
        val truth = BatchGroundTruthMapper.map(BatchSessionInput(scenario, 2, "sess-9"))
        assertEquals("sess-9", truth.sessionId)
        assertEquals("SCN-1", truth.testScenarioId)
        assertEquals(listOf("Repairs the question", "The distractors are plausible"), truth.assertions)
        assertEquals(listOf("review_question", "revalidate_corrected_question"), truth.expectedTrajectory)
        assertEquals("The inspection verdict is REPAIRED.", truth.turns.single().expectedResponse)
        assertEquals("2", truth.metadata["repeat"])
    }

    @Test
    fun `mapper omits turns when the fixture has no expected verdict`() {
        val truth = BatchGroundTruthMapper.map(BatchSessionInput(scenario.copy(expectedVerdict = null), 1, "s"))
        assertTrue(truth.turns.isEmpty())
    }

    @Test
    fun `wire request has the documented shape and scopes the job to its sessions`() {
        val json = BatchWireRequest.toJson(spec("sess-1", "sess-2"))
        assertEquals("suite_run1", json["batchEvaluationName"]?.jsonPrimitive?.content)
        val logs = json["dataSourceConfig"]!!.jsonObject["cloudWatchLogs"]!!.jsonObject
        assertEquals("ExamSpector.DEFAULT", logs["serviceNames"]!!.jsonArray.single().jsonPrimitive.content)
        assertNull(logs["logGroupNamePrefixes"])
        assertEquals(
            listOf("sess-1", "sess-2"),
            logs["filterConfig"]!!.jsonObject["sessionIds"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(2, json["evaluators"]!!.jsonArray.size)
        val metadata = json["evaluationMetadata"]!!.jsonObject["sessionMetadata"]!!.jsonArray
        assertEquals(2, metadata.size)
        val inline = metadata[0].jsonObject["groundTruth"]!!.jsonObject["inline"]!!.jsonObject
        assertEquals("Repairs the question", inline["assertions"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals(
            "review_question",
            inline["expectedTrajectory"]!!.jsonObject["toolNames"]!!.jsonArray[0].jsonPrimitive.content,
        )
        assertEquals(
            "The inspection verdict is REPAIRED.",
            inline["turns"]!!.jsonArray[0].jsonObject["expectedResponse"]!!.jsonObject["text"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `wire request omits groundTruth for a session without any`() {
        val bare = BatchGroundTruth("s1", "SCN-1")
        val json = BatchWireRequest.toJson(spec().copy(sessions = listOf(bare)))
        val entry = (json["evaluationMetadata"] as JsonObject)["sessionMetadata"] as JsonArray
        assertNull(entry[0].jsonObject["groundTruth"])
    }

    @Test
    fun `spec rejects values the service would reject`() {
        assertFailsWith<IllegalArgumentException> { spec().copy(name = "1bad name") }
        assertFailsWith<IllegalArgumentException> { spec().copy(clientToken = "short") }
        assertFailsWith<IllegalArgumentException> { spec().copy(evaluatorIds = emptyList()) }
        assertFailsWith<IllegalArgumentException> { spec().copy(evaluatorIds = (1..11).map { "e$it" }) }
        assertFailsWith<IllegalArgumentException> { spec("a", "a") }
        assertFailsWith<IllegalArgumentException> {
            BatchDataSource("svc", logGroupNames = listOf("a"), logGroupNamePrefixes = listOf("b"))
        }
        assertFailsWith<IllegalArgumentException> { BatchDataSource("svc") }
    }

    @Test
    fun `polls to a clean completion and records one judge usage with unavailable cost`() = runTest {
        val ledger = CostLedger(null)
        val port = FakePort(listOf(BatchSnapshot(BatchStatus.IN_PROGRESS), clean(1)))
        val result = runner(port, ledger).run(spec())
        assertTrue(result.clean)
        assertEquals(2, result.polls)
        assertEquals(1, ledger.summary(CostRole.JUDGE).calls)
        assertTrue(ledger.summary(CostRole.JUDGE).tokens is Figure.Unavailable)
    }

    @Test
    fun `failure outcomes are never clean`() = runTest {
        assertEquals(BatchOutcome.START_FAILED, runner(FakePort(emptyList(), failStart = true)).run(spec()).outcome)
        assertEquals(BatchOutcome.STATUS_FAILED, runner(FakePort(emptyList(), failGet = true)).run(spec()).outcome)
        assertEquals(BatchOutcome.FAILED, runner(FakePort(listOf(BatchSnapshot(BatchStatus.FAILED)))).run(spec()).outcome)
        assertEquals(BatchOutcome.STOPPED, runner(FakePort(listOf(BatchSnapshot(BatchStatus.STOPPED)))).run(spec()).outcome)
        assertEquals(
            BatchOutcome.PARTIAL,
            runner(FakePort(listOf(BatchSnapshot(BatchStatus.COMPLETED_WITH_ERRORS)))).run(spec()).outcome,
        )
        val timedOut = runner(FakePort(listOf(BatchSnapshot(BatchStatus.IN_PROGRESS))), attempts = 2).run(spec())
        assertEquals(BatchOutcome.TIMED_OUT, timedOut.outcome)
        assertEquals(2, timedOut.polls)
    }

    @Test
    fun `completed with missing coverage or failed evaluator is partial not clean`() = runTest {
        val fewer = clean(1).copy(counts = BatchSessionCounts(2, 1, 0, 1, 0))
        assertEquals(BatchOutcome.PARTIAL, runner(FakePort(listOf(fewer))).run(spec("a", "b")).outcome)
        val failedEvaluator = clean(1).copy(
            summaries = clean(1).summaries.map { it.copy(totalFailed = 1) },
        )
        assertEquals(BatchOutcome.PARTIAL, runner(FakePort(listOf(failedEvaluator))).run(spec()).outcome)
        val missingEvaluator = clean(1).copy(summaries = clean(1).summaries.take(1))
        assertEquals(BatchOutcome.PARTIAL, runner(FakePort(listOf(missingEvaluator))).run(spec()).outcome)
        assertEquals(BatchOutcome.PARTIAL, runner(FakePort(listOf(clean(1).copy(counts = null)))).run(spec()).outcome)
    }

    @Test
    fun `comparison yields deltas only when both runs are clean`() = runTest {
        val a = runner(FakePort(listOf(clean(1)))).run(spec())
        val better = clean(1).copy(
            summaries = listOf(
                BatchEvaluatorSummary("Builtin.GoalSuccessRate", null, 0.9, 1, 0),
                BatchEvaluatorSummary("Builtin.TrajectoryAnyOrderMatch", null, 1.0, 1, 0),
            ),
        )
        val b = runner(FakePort(listOf(better))).run(spec())
        val deltas = BatchComparison.compare(a, b).associateBy { it.evaluatorId }
        assertEquals(0.1, assertNotNull(deltas["Builtin.GoalSuccessRate"]?.delta), 1e-9)
        val partial = runner(FakePort(listOf(better.copy(status = BatchStatus.COMPLETED_WITH_ERRORS)))).run(spec())
        assertFalse(partial.clean)
        val none = BatchComparison.compare(a, partial)
        assertTrue(none.all { it.delta == null })
        assertEquals(0.9, none.first { it.evaluatorId == "Builtin.GoalSuccessRate" }.treatment)
    }
}
