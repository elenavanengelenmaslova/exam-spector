package nl.vintik.examspector.eval.store

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class StoreStateCheckTest {
    private fun key(sk: String) = StoreItemKey("INSPECTION#abc", sk)
    private val before = StoreSnapshot(setOf(key("META"), key("CHUNK#c1")), "hash-1")
    private val check = StoreStateCheck()

    @Test
    fun `identical snapshots are unchanged`() {
        assertEquals(StoreStateResult.Unchanged(2), check.compare(before, before.copy()))
    }

    @Test
    fun `a changed META hash is reported`() {
        val result = check.compare(before, before.copy(metaHash = "hash-2"))
        assertEquals(mapOf(StoreChange.META_CHANGED to 1), assertIs<StoreStateResult.Changed>(result).changes)
    }

    @Test
    fun `a removed item and an added item are both reported, additions only when not allowed`() {
        val after = StoreSnapshot(setOf(key("META"), key("PROPOSAL#1")), "hash-1")
        val strict = assertIs<StoreStateResult.Changed>(check.compare(before, after))
        assertEquals(mapOf(StoreChange.ITEM_REMOVED to 1, StoreChange.UNEXPECTED_ITEM_ADDED to 1), strict.changes)
        val lenient = assertIs<StoreStateResult.Changed>(StoreStateCheck(setOf("PROPOSAL#")).compare(before, after))
        assertEquals(mapOf(StoreChange.ITEM_REMOVED to 1), lenient.changes)
    }

    @Test
    fun `an allowed added item keeps the store unchanged`() {
        val after = before.copy(itemKeys = before.itemKeys + key("REPORT"))
        assertEquals(StoreStateResult.Unchanged(3), StoreStateCheck(setOf("REPORT")).compare(before, after))
    }

    @Test
    fun `a missing snapshot or missing META is unknowable, never unchanged`() {
        assertIs<StoreStateResult.Unknowable>(check.compare(null, before))
        assertIs<StoreStateResult.Unknowable>(check.compare(before, null))
        assertIs<StoreStateResult.Unknowable>(check.compare(before.copy(metaHash = null), before))
        // META present before but gone after is a change, not unknowable.
        assertIs<StoreStateResult.Changed>(check.compare(before, before.copy(metaHash = null)))
    }

    @Test
    fun `changes carry no keys or hashes`() {
        val text = check.compare(before, before.copy(metaHash = "hash-2", itemKeys = emptySet())).toString()
        assertEquals(false, "hash" in text || "INSPECTION#" in text)
    }

    @Test
    fun `verify reads the port once and compares with the before snapshot`() = runBlocking {
        val port = FakeStoreSnapshotPort(mapOf("abc" to listOf(before.copy(metaHash = "other"))))
        assertIs<StoreStateResult.Changed>(check.verify(port, "abc", before))
        assertEquals(1, port.reads)
        assertIs<StoreStateResult.Unknowable>(check.verify(FakeStoreSnapshotPort(), "abc", before))
        assertNull(FakeStoreSnapshotPort().snapshot("nope"))
    }

    @Test
    fun `the fake replays queued snapshots in order and repeats the last`() = runBlocking {
        val port = FakeStoreSnapshotPort()
        val after = before.copy(metaHash = "x")
        port.enqueue("abc", before)
        port.enqueue("abc", after)
        assertEquals(before, port.snapshot("abc"))
        assertEquals(after, port.snapshot("abc"))
        assertEquals(after, port.snapshot("abc"))
    }
}
