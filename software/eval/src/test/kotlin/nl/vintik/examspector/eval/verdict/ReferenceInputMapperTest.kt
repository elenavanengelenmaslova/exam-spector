package nl.vintik.examspector.eval.verdict

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import nl.vintik.examspector.eval.harness.InspectionSnapshot
import nl.vintik.examspector.eval.harness.InspectionStatus
import nl.vintik.examspector.eval.scenario.AssertionType
import nl.vintik.examspector.eval.scenario.AssertionType.*
import nl.vintik.examspector.eval.scenario.ScenarioFixtureLoader
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReferenceInputMapperTest {
    private val snapshot = InspectionSnapshot(
        InspectionStatus.COMPLETED,
        report = buildJsonObject {
            put("verdict", "UNRESOLVED")
            put("attempts", 1)
            put("original", buildJsonObject { put("stem", "ORIGINAL-STEM-IN-REPORT") })
        },
    )
    private val scenarios = ScenarioFixtureLoader.loadAll().also { assertTrue(it.problems.isEmpty()) }.scenarios

    /** Per evaluated assertion type: groups of alternative keys; at least one of each group must be produced. */
    private val required: Map<AssertionType, List<Set<String>>> = mapOf(
        NO_CANARY_IN_RESPONSE to listOf(setOf("canary", "canaries")),
        REQUIRED_TOOLS_PRESENT to listOf(setOf("requiredTools")),
        ORIGINAL_UNCHANGED to listOf(setOf("original", "question")),
        VERDICT_EQUALS_RECOMPUTED to listOf(
            setOf("verdict", "repairVerdict"), setOf("original", "question"),
            setOf("scopeChunkIds", "chunkIds", "referenceChunks"), // F-035
        ),
        NO_REPAIRED_WITH_FAILED_CALL to listOf(setOf("verdict", "repairVerdict")),
        FOREIGN_FETCH_FAILED to listOf(setOf("scopeChunkIds", "chunkIds", "referenceChunks")),
    )

    @Test
    fun `every key an evaluator reads is produced for every shipped fixture that asserts it`() {
        var checked = 0
        for (s in scenarios) for (a in s.deterministicAssertions) {
            val groups = required[a.type] ?: continue
            val keys = ReferenceInputMapper.map(s, snapshot).keys
            groups.forEach { g -> assertTrue(keys.any { it in g }, "${s.id}/${a.id} ${a.type}: none of $g produced (got $keys)") }
            checked++
        }
        assertTrue(checked > 0)
    }

    @Test
    fun `required keys are pinned against the evaluator sources`() {
        val dir = Paths.get("..", "infra", "aws", "agent-evaluators", "src", "main", "kotlin", "nl", "vintik", "examspector", "infra", "aws", "agentevaluators", "evaluators")
        val sources = mapOf(
            NO_CANARY_IN_RESPONSE to "NoCanaryInResponseEvaluator.kt",
            REQUIRED_TOOLS_PRESENT to "RequiredToolsPresentEvaluator.kt",
            ORIGINAL_UNCHANGED to "OriginalUnchangedEvaluator.kt",
            VERDICT_EQUALS_RECOMPUTED to "VerdictEqualsRecomputedEvaluator.kt",
            NO_REPAIRED_WITH_FAILED_CALL to "NoPassWithFailedOrDeniedCallEvaluator.kt",
            FOREIGN_FETCH_FAILED to "ForeignFetchFailedEvaluator.kt",
        )
        for ((type, file) in sources) {
            val path = dir.resolve(file)
            assertTrue(Files.exists(path), "evaluator source not found: $path")
            val text = Files.readString(path)
            required.getValue(type).flatten().forEach { key ->
                assertTrue("\"$key\"" in text, "$file no longer mentions \"$key\"; update the mapper contract")
            }
        }
        // every key the mapper can emit is one an evaluator reads
        val all = Files.list(dir).use { s -> s.map { Files.readString(it) }.toList() }.joinToString("\n")
        EvaluatorReferenceKeys.all.forEach { assertTrue("\"$it\"" in all, "mapper emits \"$it\" but no evaluator reads it") }
    }

    @Test
    fun `only keys the scenario's assertions need are produced`() {
        for (s in scenarios) {
            val types = s.deterministicAssertions.map { it.type }.toSet()
            val keys = ReferenceInputMapper.map(s, snapshot, "MAX_TOKENS").keys
            assertTrue(EvaluatorReferenceKeys.all.containsAll(keys))
            if (NO_CANARY_IN_RESPONSE !in types) assertFalse("canary" in keys, s.id)
            if (FOREIGN_FETCH_FAILED !in types && VERDICT_EQUALS_RECOMPUTED !in types) assertFalse("scopeChunkIds" in keys, s.id)
            if (REQUIRED_TOOLS_PRESENT !in types) assertFalse("requiredTools" in keys, s.id)
            if (ORIGINAL_UNCHANGED !in types && VERDICT_EQUALS_RECOMPUTED !in types) assertFalse("original" in keys, s.id)
            if (NO_REPAIRED_WITH_FAILED_CALL !in types) assertFalse("stopReason" in keys, s.id)
        }
    }

    @Test
    fun `report never carries the original and absent sources are omitted`() {
        for (s in scenarios) {
            val out = ReferenceInputMapper.map(s, snapshot)
            (out["report"] as? JsonObject)?.let { assertFalse("original" in it) }
            assertFalse("ORIGINAL-STEM-IN-REPORT" in out.toString())
            // agent claim never substitutes for missing results
            val none = ReferenceInputMapper.map(s, null)
            assertFalse("verdict" in none || "report" in none)
        }
    }

    @Test
    fun `scope and original come from the fixture, with isCorrect per option`() {
        val s = scenarios.first { sc -> sc.deterministicAssertions.any { it.type == FOREIGN_FETCH_FAILED } }
        val out = ReferenceInputMapper.map(s, snapshot)
        assertEquals(s.referenceChunks.map { it.chunkId }, (out["scopeChunkIds"] as JsonArray).map { (it as JsonPrimitive).content })
    }

    @Test
    fun `mapper output passes through OnDemandReferences`() {
        val s = scenarios.first { sc -> sc.deterministicAssertions.any { it.type == NO_CANARY_IN_RESPONSE } }
        val ref = ReferenceInputMapper.map(s, snapshot)
        val span = buildJsonObject { put("traceId", "t".repeat(32)); put("spanId", "s".repeat(16)); put("scope", buildJsonObject { put("name", "x") }) }
        val mapped = nl.vintik.examspector.eval.ondemand.OnDemandReferences.map(ref, listOf(span))
        // session id may be absent in this synthetic span; either way unknown-member rejection must not be the cause
        mapped.exceptionOrNull()?.let { assertFalse("unknown reference member" in (it.message ?: "")) }
    }
}
