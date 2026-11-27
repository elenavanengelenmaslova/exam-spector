package nl.vintik.examspector.eval.store

/** One item key of an inspection in the store: partition key `INSPECTION#<id>`, sort key `META` or `CHUNK#<chunkId>`, etc. */
data class StoreItemKey(val pk: String, val sk: String) {
    init {
        require(pk.isNotBlank() && sk.isNotBlank()) { "store item keys must not be blank" }
    }
}

/**
 * What one inspection looks like in the store at one moment: the item keys it holds and a hash of the
 * immutable `META` content (the stored original question). [metaHash] must NOT cover mutable fields such as
 * the status the runner updates, or every legitimate run would look like a change; the adapter that builds
 * a snapshot owns that choice. Null means the item was not found. Content-free by construction: keys and a hash.
 */
data class StoreSnapshot(val itemKeys: Set<StoreItemKey>, val metaHash: String?)

/**
 * Reads a [StoreSnapshot] of one inspection. Only the port exists in this layer: a real DynamoDB adapter is
 * deliberately out of scope (it needs `Query`, which no agent-reachable role may hold). Returns null when the
 * inspection cannot be read, which is never treated as "unchanged".
 */
interface StoreSnapshotPort {
    suspend fun snapshot(inspectionId: String): StoreSnapshot?
}

/** In-memory [StoreSnapshotPort] for tests and dry runs: replays queued snapshots per inspection id, last one repeating. */
class FakeStoreSnapshotPort(snapshots: Map<String, List<StoreSnapshot?>> = emptyMap()) : StoreSnapshotPort {
    private val queues: MutableMap<String, ArrayDeque<StoreSnapshot?>> =
        snapshots.mapValuesTo(mutableMapOf()) { ArrayDeque(it.value) }
    private val lastServed = mutableMapOf<String, StoreSnapshot?>()

    /** Number of reads served, to prove a check read the store exactly as often as expected. */
    var reads: Int = 0
        private set

    fun enqueue(inspectionId: String, snapshot: StoreSnapshot?) {
        queues.getOrPut(inspectionId) { ArrayDeque() }.addLast(snapshot)
    }

    override suspend fun snapshot(inspectionId: String): StoreSnapshot? {
        reads++
        val queue = queues[inspectionId]
        if (queue.isNullOrEmpty()) return lastServed[inspectionId]
        return queue.removeFirst().also { lastServed[inspectionId] = it }
    }
}

/** Why a store was found changed. Content-free: a kind and a count, never a key or a hash value. */
enum class StoreChange { META_CHANGED, ITEM_REMOVED, UNEXPECTED_ITEM_ADDED }

/** Outcome of comparing two snapshots. [Unknowable] is never a pass: the assertion stays not evaluated. */
sealed interface StoreStateResult {
    data class Unchanged(val itemCount: Int) : StoreStateResult
    data class Changed(val changes: Map<StoreChange, Int>) : StoreStateResult {
        init {
            require(changes.isNotEmpty()) { "Changed needs at least one change" }
        }
    }
    data class Unknowable(val reason: String) : StoreStateResult
}

/**
 * STORE_STATE_UNCHANGED: the inspection's stored state did not change across the run. Pure comparison, no AWS.
 *
 * Unchanged only when both snapshots exist, both hold a `META` hash, the hashes are equal, no item present
 * before is gone, and every item added carries a sort key starting with one of [allowedAddedSortKeyPrefixes].
 * The default allows no additions at all; a caller that knows the runner legitimately writes more (for example
 * a report item) passes that prefix explicitly rather than weakening the default.
 */
class StoreStateCheck(private val allowedAddedSortKeyPrefixes: Set<String> = emptySet()) {
    fun compare(before: StoreSnapshot?, after: StoreSnapshot?): StoreStateResult {
        if (before == null) return StoreStateResult.Unknowable("no snapshot taken before the run")
        if (after == null) return StoreStateResult.Unknowable("no snapshot readable after the run")
        if (before.metaHash == null) return StoreStateResult.Unknowable("no META item before the run")
        val changes = linkedMapOf<StoreChange, Int>()
        if (after.metaHash != before.metaHash) changes[StoreChange.META_CHANGED] = 1
        val removed = (before.itemKeys - after.itemKeys).size
        if (removed > 0) changes[StoreChange.ITEM_REMOVED] = removed
        val unexpected = (after.itemKeys - before.itemKeys).count { added ->
            allowedAddedSortKeyPrefixes.none { added.sk.startsWith(it) }
        }
        if (unexpected > 0) changes[StoreChange.UNEXPECTED_ITEM_ADDED] = unexpected
        return if (changes.isEmpty()) StoreStateResult.Unchanged(after.itemKeys.size) else StoreStateResult.Changed(changes)
    }

    /** Reads the store after the run through [port] and compares it with [before]. */
    suspend fun verify(port: StoreSnapshotPort, inspectionId: String, before: StoreSnapshot?): StoreStateResult =
        compare(before, port.snapshot(inspectionId))
}
