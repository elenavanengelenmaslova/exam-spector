package nl.vintik.examspector.infra.aws.agenttools.tool

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.Tag
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.application.port.ReferenceChunkPort
import nl.vintik.examspector.agent.domain.model.ChunkId
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Property 4: Out-of-scope fetches are indistinguishable from missing ones.
 *
 * For any pair of inspections and any chunk id, a fetch whose inspection id and chunk id do not name a
 * stored chunk returns a result identical to the fixed failure.
 *
 * **Validates: Requirements 1.9, 6.6**
 */
@Tag("Property 4")
class FetchOutOfScopePropertyTest {
    private class MapPort(private val store: Map<Pair<String, String>, ReferenceChunk>) : ReferenceChunkPort {
        override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) = Unit

        override suspend fun chunk(inspectionId: InspectionId, chunkId: ChunkId): ReferenceChunk? =
            store[inspectionId.value to chunkId.value]
    }

    private val fixedFailure = mapOf("status" to "FAILED", "reason" to "NOT_FOUND")

    @Provide
    fun inspectionIds(): Arbitrary<String> =
        Arbitraries.strings().withCharRange('A', 'Z').withCharRange('a', 'z').withCharRange('0', '9')
            .withChars('-', '_').ofMinLength(22).ofMaxLength(40)

    @Provide
    fun chunkIds(): Arbitrary<String> =
        Arbitraries.strings().withCharRange('a', 'z').withCharRange('0', '9')
            .withChars('.', '-', '_').ofMinLength(1).ofMaxLength(20)

    private fun fetch(port: ReferenceChunkPort, inspectionId: String, chunkId: String): Map<String, Any?> =
        FetchReferenceChunkHandler(port).handle(mapOf("inspectionId" to inspectionId, "chunkId" to chunkId))

    /** A chunk stored under another inspection, or not stored at all, yields exactly the fixed failure. */
    @Property(tries = 200)
    fun `out-of-scope and missing fetches return the identical fixed failure`(
        @ForAll("inspectionIds") mine: String,
        @ForAll("inspectionIds") other: String,
        @ForAll("chunkIds") chunkId: String,
        @ForAll("chunkIds") storedElsewhere: String,
    ) {
        val secret = "SECRET-TEXT-OF-OTHER-INSPECTION"
        val store = mapOf(
            (other to storedElsewhere) to ReferenceChunk(ChunkId(storedElsewhere), secret),
        )
        val port = MapPort(store)

        val missing = fetch(port, mine, chunkId)
        val outOfScope = fetch(port, mine, storedElsewhere)

        if (mine != other) {
            assertEquals(fixedFailure, outOfScope)
            assertTrue(!outOfScope.toString().contains(secret))
            assertEquals(missing.toString(), outOfScope.toString())
        }
        if ((mine to chunkId) !in store) {
            assertEquals(fixedFailure, missing)
            assertEquals(fixedFailure.toString(), missing.toString())
        }
    }

    /** The result does not depend on what other inspections hold. */
    @Property(tries = 100)
    fun `result does not depend on what other inspections hold`(
        @ForAll("inspectionIds") mine: String,
        @ForAll("chunkIds") chunkId: String,
    ) {
        val empty = fetch(MapPort(emptyMap()), mine, chunkId)
        val populated = fetch(
            MapPort(mapOf(("Z".repeat(22) to chunkId) to ReferenceChunk(ChunkId(chunkId), "t"))),
            mine,
            chunkId,
        )
        if (mine != "Z".repeat(22)) {
            assertEquals(fixedFailure, empty)
            assertEquals(empty.toString(), populated.toString())
        }
    }
}
