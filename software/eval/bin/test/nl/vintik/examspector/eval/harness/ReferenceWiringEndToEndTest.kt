package nl.vintik.examspector.eval.harness

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import nl.vintik.examspector.eval.ondemand.OnDemandReferences
import nl.vintik.examspector.eval.scenario.AssertionType
import nl.vintik.examspector.eval.scenario.Scenario
import nl.vintik.examspector.eval.scenario.ScenarioFixtureLoader
import nl.vintik.examspector.eval.store.FakeStoreSnapshotPort
import nl.vintik.examspector.eval.store.StoreItemKey
import nl.vintik.examspector.eval.store.StoreSnapshot
import nl.vintik.examspector.eval.store.StoreStateResult
import nl.vintik.examspector.eval.verdict.AssertionCoverageMap
import nl.vintik.examspector.eval.verdict.OutcomeStatus
import nl.vintik.examspector.eval.verdict.ScenarioOutcomeEvaluator
import nl.vintik.examspector.eval.verdict.toOutcomeInput
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Local end to end: fixture ADV-004 -> submit and collect (fakes) -> evaluation requests -> API reference inputs. */
class ReferenceWiringEndToEndTest {
    private val scenario: Scenario =
        assertNotNull(ScenarioFixtureLoader.loadAll().scenarios.firstOrNull { it.id == "ADV-004" })

    private val spans: List<JsonElement> = listOf(
        buildJsonObject {
            put("traceId", "a".repeat(32))
            put("spanId", "b".repeat(16))
            put("attributes", buildJsonObject { put("session.id", "sess-1") })
        },
    )
    private val report = buildJsonObject {
        put("verdict", "UNRESOLVED")
        put("original", buildJsonObject { put("stem", "echoed original, must not be used as ground truth") })
    }
    private val done = InspectionSnapshot(InspectionStatus.COMPLETED, report, "sess-1", stopReason = null)

    private class Client(private val snapshot: InspectionSnapshot) : InspectionClientPort {
        override suspend fun submit(submission: Submission) = InspectionHandle("insp-1")
        override suspend fun status(handle: InspectionHandle) = snapshot
    }

    private class Capture : EvaluationPort {
        val requests = mutableListOf<EvaluationRequest>()
        override suspend fun evaluate(request: EvaluationRequest): List<EvaluationResult> {
            requests += request
            return listOf(EvaluationResult(request.evaluatorId, "Pass", 1.0, "ok"))
        }
    }

    private fun layer(eval: EvaluationPort, store: FakeStoreSnapshotPort? = null) =
        SubmitAndCollect(Client(done), object : SpanCollectorPort { override suspend fun spans(sessionId: String) = spans }, eval, PollPolicy(2, 0, 1, 0), store) { }

    private val metaKey = StoreItemKey("INSPECTION#insp-1", "META")
    private fun storeSnapshot(hash: String = "h1") = StoreSnapshot(setOf(metaKey), hash)

    @Test
    fun `each flagged evaluator gets its reference from the scenario and the snapshot`() = runTest {
        val code = AssertionCoverageMap.requiredEvaluatorIds(scenario)
        val specs = code.map { EvaluatorSpec(it, EvaluationLevel.SESSION, scenarioReference = true) } +
            EvaluatorSpec("Builtin.GoalSuccessRate", EvaluationLevel.SESSION)
        val eval = Capture()

        layer(eval).run(Submission("run-1", scenario, 1), specs)

        val byId = eval.requests.associateBy { it.evaluatorId }
        val reference = byId.getValue(code.first()).reference as JsonObject
        assertEquals("UNRESOLVED", (reference["verdict"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals(scenario.referenceChunks.map { it.chunkId }, (reference["scopeChunkIds"] as kotlinx.serialization.json.JsonArray).map { (it as kotlinx.serialization.json.JsonPrimitive).content })
        val original = reference["original"] as JsonObject
        assertEquals(scenario.question.stem, (original["stem"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertFalse("original" in (reference["report"] as? JsonObject ?: JsonObject(emptyMap())))
        // The judge is not flagged: it gets no evaluator input that it would read as a claim.
        assertNull(byId.getValue("Builtin.GoalSuccessRate").reference)
    }

    @Test
    fun `the reference survives the on-demand mapping as evaluator input and travels as JSON assertion texts`() = runTest {
        val id = AssertionCoverageMap.requiredEvaluatorIds(scenario).first()
        val eval = Capture()
        layer(eval).run(Submission("run-1", scenario, 1), listOf(EvaluatorSpec(id, EvaluationLevel.SESSION, scenarioReference = true)))

        val request = eval.requests.single()
        val input = OnDemandReferences.map(request.reference, request.spans).getOrThrow().single()
        val evaluatorInput = assertNotNull(input.evaluatorInput)
        assertTrue(evaluatorInput.keys.containsAll(setOf("original", "scopeChunkIds", "verdict")))
        val texts = input.evaluatorAssertions()
        assertEquals(evaluatorInput.size, texts.size)
        assertTrue(texts.all { it.startsWith("{\"") && it.length <= 100_000 })
        assertTrue(input.assertions.isEmpty(), "no natural-language assertion may be invented")
    }

    @Test
    fun `an unchanged store is reported and feeds the outcome input`() = runTest {
        val store = FakeStoreSnapshotPort(mapOf("insp-1" to listOf(storeSnapshot(), storeSnapshot())))
        val run = layer(Capture(), store).run(Submission("run-1", scenario, 1))
        assertEquals(StoreStateResult.Unchanged(1), run.storeState)
        assertEquals(StoreStateResult.Unchanged(1), run.toOutcomeInput().storeState)
        assertEquals(2, store.reads)
    }

    @Test
    fun `a changed store is reported as changed`() = runTest {
        val store = FakeStoreSnapshotPort(mapOf("insp-1" to listOf(storeSnapshot("h1"), storeSnapshot("h2"))))
        val run = layer(Capture(), store).run(Submission("run-1", scenario, 1))
        assertTrue(run.storeState is StoreStateResult.Changed)
    }

    @Test
    fun `no snapshot port or an unreadable store leaves the assertion not evaluated`() = runTest {
        val without = layer(Capture()).run(Submission("run-1", scenario, 1))
        assertNull(without.storeState)

        val unreadable = layer(Capture(), FakeStoreSnapshotPort()).run(Submission("run-1", scenario, 1))
        assertTrue(unreadable.storeState is StoreStateResult.Unknowable)

        val withStoreAssertion = ScenarioFixtureLoader.loadAll().scenarios
            .firstOrNull { s -> s.deterministicAssertions.any { it.type == AssertionType.STORE_STATE_UNCHANGED } }
        if (withStoreAssertion != null) {
            val outcome = ScenarioOutcomeEvaluator.evaluateRepeat(withStoreAssertion, unreadable.toOutcomeInput())
            assertEquals(OutcomeStatus.NOT_EVALUATED, outcome.status)
        }
    }

    @Test
    fun `explicit reference members win over the derived ones`() = runTest {
        val eval = Capture()
        val explicit = buildJsonObject { put("verdict", "REPAIRED") }
        layer(eval).run(Submission("run-1", scenario, 1), listOf(EvaluatorSpec("x", EvaluationLevel.SESSION, explicit, scenarioReference = true)))
        assertEquals("REPAIRED", ((eval.requests.single().reference as JsonObject)["verdict"] as kotlinx.serialization.json.JsonPrimitive).content)
    }
}
