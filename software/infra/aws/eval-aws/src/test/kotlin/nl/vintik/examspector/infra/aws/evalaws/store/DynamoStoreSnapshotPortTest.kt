package nl.vintik.examspector.infra.aws.evalaws.store

import kotlinx.coroutines.test.runTest
import nl.vintik.examspector.eval.store.StoreItemKey
import nl.vintik.examspector.eval.store.StoreSnapshotPortFactory
import nl.vintik.examspector.eval.store.StoreStateCheck
import nl.vintik.examspector.eval.store.StoreStateResult
import java.util.ServiceLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Fake reader only: AWS is never called. */
class DynamoStoreSnapshotPortTest {
    private class FakeReader(
        var keys: List<StoreItemKey> = emptyList(),
        var meta: ImmutableMeta? = null,
        var failure: Exception? = null,
    ) : StoreReader {
        val requestedPks = mutableListOf<String>()
        override suspend fun listKeys(pk: String): List<StoreItemKey> {
            requestedPks += pk
            failure?.let { throw it }
            return keys
        }
        override suspend fun readMeta(pk: String): ImmutableMeta? {
            failure?.let { throw it }
            return meta
        }
    }

    private val pk = "INSPECTION#abc"
    private val meta = ImmutableMeta("""{"stem":"secret stem"}""", null, listOf("c1"))

    @Test
    fun `snapshot lists keys under the store's own partition key and hashes META`() = runTest {
        val reader = FakeReader(listOf(StoreItemKey(pk, "META"), StoreItemKey(pk, "CHUNK#c1")), meta)
        val snapshot = assertNotNull(DynamoStoreSnapshotPort(reader).snapshot("abc"))
        assertEquals(listOf(pk), reader.requestedPks)
        assertEquals(setOf(StoreItemKey(pk, "META"), StoreItemKey(pk, "CHUNK#c1")), snapshot.itemKeys)
        assertEquals(64, snapshot.metaHash?.length)
    }

    @Test
    fun `a missing META gives a null hash and the check treats it as unknowable`() = runTest {
        val port = DynamoStoreSnapshotPort(FakeReader(emptyList(), null))
        val snapshot = assertNotNull(port.snapshot("abc"))
        assertNull(snapshot.metaHash)
        assertIs<StoreStateResult.Unknowable>(StoreStateCheck().compare(snapshot, snapshot))
    }

    @Test
    fun `the hash covers immutable content only and changes when the original changes`() {
        val base = DynamoStoreSnapshotPort.hashOf(meta)
        assertEquals(base, DynamoStoreSnapshotPort.hashOf(meta.copy()))
        assertNotEquals(base, DynamoStoreSnapshotPort.hashOf(meta.copy(question = """{"stem":"changed"}""")))
        assertNotEquals(base, DynamoStoreSnapshotPort.hashOf(meta.copy(examContext = "x")))
        assertNotEquals(base, DynamoStoreSnapshotPort.hashOf(meta.copy(chunkIds = listOf("c1", "c2"))))
        // length prefixing: moving content between fields cannot collide
        assertNotEquals(
            DynamoStoreSnapshotPort.hashOf(ImmutableMeta("ab", "c", emptyList())),
            DynamoStoreSnapshotPort.hashOf(ImmutableMeta("a", "bc", emptyList())),
        )
    }

    @Test
    fun `a read failure is unknowable, never a throw`() = runTest {
        val port = DynamoStoreSnapshotPort(FakeReader(failure = IllegalStateException("AccessDenied")))
        assertNull(port.snapshot("abc"))
    }

    @Test
    fun `a blank inspection id is unknowable without reading`() = runTest {
        val reader = FakeReader()
        assertNull(DynamoStoreSnapshotPort(reader).snapshot(" "))
        assertTrue(reader.requestedPks.isEmpty())
    }

    @Test
    fun `an unchanged store compares as unchanged and a changed original is detected`() = runTest {
        val keys = listOf(StoreItemKey(pk, "META"))
        val reader = FakeReader(keys, meta)
        val port = DynamoStoreSnapshotPort(reader)
        val before = port.snapshot("abc")
        assertIs<StoreStateResult.Unchanged>(StoreStateCheck().verify(port, "abc", before))
        reader.meta = meta.copy(question = "tampered")
        assertIs<StoreStateResult.Changed>(StoreStateCheck().verify(port, "abc", before))
    }

    @Test
    fun `the factory is registered for ServiceLoader and builds a port without calling AWS`() = runTest {
        val registered = ServiceLoader.load(StoreSnapshotPortFactory::class.java).toList()
        assertTrue(registered.any { it is DynamoStoreSnapshotPortFactory })
        // Table variable unset: an always-unknowable port, no client built.
        assertNull(DynamoStoreSnapshotPortFactory(emptyMap()).create().snapshot("abc"))
    }
}
