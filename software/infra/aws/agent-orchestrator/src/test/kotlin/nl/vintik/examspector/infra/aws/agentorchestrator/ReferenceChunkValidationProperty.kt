package nl.vintik.examspector.infra.aws.agentorchestrator

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent
import io.mockk.mockk
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.VerdictOutcome
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.InspectionSnapshot
import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.application.port.ReferenceChunkPort
import nl.vintik.examspector.agent.application.port.RepairStorePort
import nl.vintik.examspector.agent.application.port.StoredInspection
import nl.vintik.examspector.agent.domain.model.ChunkId
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Feature: investigative-review-and-repair, Property 1: Reference-chunk validation accepts exactly the
 * valid requests.
 *
 * The oracle below restates Requirements 1.1 to 1.4 independently of the validator. A request is accepted
 * (202, one persisted inspection) iff it has at most 20 chunks, each with a unique id of 1 to 64 characters
 * from `[A-Za-z0-9._-]`, non-blank text of at most 20,000 characters, and a source that is absent or 1 to
 * 500 characters. Otherwise the answer is 400, the fake store is empty, the runner is never invoked, and the
 * message names a chunk by index only (never its id, text or source).
 *
 * **Validates: Requirements 1.1, 1.2, 1.3, 1.4**
 */
class ReferenceChunkValidationProperty {

    /** A generated chunk; null fields model an absent JSON field. */
    data class Chunk(val id: String?, val text: String?, val source: String?)

    private class Harness {
        val created = mutableListOf<Pair<Inspection, List<ReferenceChunk>>>()
        val invoked = mutableListOf<InspectionId>()

        private val chunkPort = object : ReferenceChunkPort {
            override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) {
                created += inspection to chunks
            }

            override suspend fun chunk(inspectionId: InspectionId, chunkId: ChunkId): ReferenceChunk? = null
        }
        private val storePort = object : RepairStorePort {
            override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) = error("unused")
            override suspend fun snapshot(inspectionId: InspectionId): InspectionSnapshot? = null
            override suspend fun markRunning(inspectionId: InspectionId) = Unit
            override suspend fun load(inspectionId: InspectionId): StoredInspection? = null
            override suspend fun complete(inspectionId: InspectionId, outcome: VerdictOutcome) = Unit
            override suspend fun fail(inspectionId: InspectionId, reason: FailureReason) = Unit
        }
        private val invoker = object : LambdaInvokerPort {
            override suspend fun invokeRunner(inspectionId: InspectionId) {
                invoked += inspectionId
            }
        }
        val handler = InspectionApiHandler(chunkPort, storePort, invoker)
    }

    private val context = mockk<Context>(relaxed = true)

    @Property(tries = 300)
    fun `Property 1 validation accepts exactly the valid requests`(@ForAll("chunkLists") chunks: List<Chunk>) {
        val harness = Harness()
        val response = harness.handler.handleRequest(post(chunks), context)

        if (isValid(chunks)) {
            assertEquals(202, response.statusCode)
            assertEquals(1, harness.created.size)
            assertEquals(chunks.map { it.id }, harness.created.single().second.map { it.chunkId.value })
        } else {
            assertEquals(400, response.statusCode)
            assertTrue(harness.created.isEmpty(), "an invalid request must leave the store empty")
            assertTrue(harness.invoked.isEmpty(), "an invalid request must not invoke the runner")
            val message = Json.parseToJsonElement(response.body).jsonObject.getValue("error").jsonPrimitive.content
            chunks.forEach { chunk ->
                listOfNotNull(chunk.id, chunk.text, chunk.source).filter { it.length >= 4 }.forEach {
                    assertFalse(message.contains(it), "the error must not echo chunk content")
                }
            }
        }
    }

    @Property(tries = 100)
    fun `Property 1 error names the offending chunk by index`(@ForAll("invalidLists") chunks: List<Chunk>) {
        val harness = Harness()
        val response = harness.handler.handleRequest(post(chunks), context)
        assertEquals(400, response.statusCode)
        val message = Json.parseToJsonElement(response.body).jsonObject.getValue("error").jsonPrimitive.content
        assertTrue(Regex("index \\d+").containsMatchIn(message), "message must name a chunk by index: $message")
    }

    // ---- oracle -------------------------------------------------------------------------------------------

    private fun isValid(chunks: List<Chunk>): Boolean {
        if (chunks.size > 20) return false
        val ids = chunks.map { it.id }
        if (ids.toSet().size != ids.size) return false
        val idFormat = Regex("^[A-Za-z0-9._-]{1,64}$")
        return chunks.all { c ->
            c.id != null && idFormat.matches(c.id) &&
                c.text != null && c.text.isNotBlank() && c.text.length <= 20_000 &&
                (c.source == null || c.source.length in 1..500)
        }
    }

    // ---- generators ---------------------------------------------------------------------------------------

    @Provide
    fun chunkLists(): Arbitrary<List<Chunk>> =
        Arbitraries.integers().between(0, 22).flatMap { size ->
            Arbitraries.integers().between(0, 99).list().ofSize(size).flatMap { seeds ->
                chunk().list().ofSize(size).map { raw -> withDuplicates(raw, seeds) }
            }
        }

    /** Lists that are invalid by construction, with 1 to 20 entries so an index is always nameable. */
    @Provide
    fun invalidLists(): Arbitrary<List<Chunk>> =
        Arbitraries.integers().between(1, 20).flatMap { size ->
            chunk().list().ofSize(size).map { raw ->
                raw.toMutableList().also { it[it.lastIndex] = it.last().copy(text = " ") }.toList()
            }
        }

    /** Occasionally copies an earlier id over a later one so uniqueness is exercised. */
    private fun withDuplicates(raw: List<Chunk>, seeds: List<Int>): List<Chunk> =
        raw.mapIndexed { i, c -> if (i > 0 && seeds[i] < 10) c.copy(id = raw[seeds[i] % i].id) else c }

    private fun chunk(): Arbitrary<Chunk> = Arbitraries.integers().between(0, 1_000_000).flatMap { n ->
        val ids: Arbitrary<String> = Arbitraries.frequencyOf(
            net.jqwik.api.Tuple.of(9, Arbitraries.just("id-$n.x_Y")),
            net.jqwik.api.Tuple.of(
                1,
                Arbitraries.of("", "has space $n", "bad!id$n", "a".repeat(65), "a".repeat(64), "é$n"),
            ),
        )
        val texts: Arbitrary<String?> = Arbitraries.frequencyOf(
            net.jqwik.api.Tuple.of(8, Arbitraries.just<String?>("TEXT-$n")),
            net.jqwik.api.Tuple.of(1, Arbitraries.of<String?>("", "   ", "a".repeat(20_000), "a".repeat(20_001))),
            net.jqwik.api.Tuple.of(1, Arbitraries.just<String?>(null)),
        )
        val sources: Arbitrary<String?> = Arbitraries.frequencyOf(
            net.jqwik.api.Tuple.of(6, Arbitraries.just<String?>(null)),
            net.jqwik.api.Tuple.of(2, Arbitraries.just<String?>("SRC-$n")),
            net.jqwik.api.Tuple.of(1, Arbitraries.of<String?>("", "s", "a".repeat(500), "a".repeat(501))),
        )
        net.jqwik.api.Combinators.combine(ids, texts, sources).`as` { id, text, source -> Chunk(id, text, source) }
    }

    private fun post(chunks: List<Chunk>): APIGatewayProxyRequestEvent {
        val array = JsonArray(
            chunks.map {
                JsonObject(
                    buildMap {
                        if (it.id != null) put("chunkId", JsonPrimitive(it.id))
                        if (it.text != null) put("text", JsonPrimitive(it.text))
                        if (it.source != null) put("source", JsonPrimitive(it.source))
                    },
                )
            },
        )
        val body = JsonObject(
            mapOf(
                "stem" to JsonPrimitive("A valid stem"),
                "format" to JsonPrimitive("SINGLE_ANSWER"),
                "options" to Json.parseToJsonElement(
                    """[{"id":"a","text":"A","isCorrect":true},{"id":"b","text":"B","isCorrect":false}]""",
                ),
                "referenceChunks" to array,
            ),
        )
        return APIGatewayProxyRequestEvent()
            .withHttpMethod("POST")
            .withHeaders(mapOf("content-type" to "application/json"))
            .withBody(body.toString())
    }
}
