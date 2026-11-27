package nl.vintik.examspector.infra.aws.evalaws.store

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.eval.store.StoreItemKey
import nl.vintik.examspector.eval.store.StoreSnapshot
import nl.vintik.examspector.eval.store.StoreSnapshotPort
import nl.vintik.examspector.infra.aws.agentstore.DynamoReferenceChunkStore
import nl.vintik.examspector.infra.aws.agentstore.DynamoRepairStore
import java.security.MessageDigest

private val logger = KotlinLogging.logger {}

/**
 * The immutable content of an inspection's `META` item: the stored original question, the optional exam
 * context and the chunk ids, all written once by the store's create-once `PutItem`. Status, verdict, findings,
 * report and failure reason are mutable and are deliberately absent, so a legitimate run never looks like a change.
 */
data class ImmutableMeta(val question: String?, val examContext: String?, val chunkIds: List<String>)

/** The two reads the snapshot needs, as an interface so tests use a fake and never touch AWS. */
interface StoreReader {
    /** Every `(pk, sk)` key under [pk], following pagination. Keys only: no item content is read. */
    suspend fun listKeys(pk: String): List<StoreItemKey>

    /** The immutable attributes of the `META` item, or null when the item does not exist. */
    suspend fun readMeta(pk: String): ImmutableMeta?
}

/**
 * Read-only [StoreSnapshotPort] over the inspection store.
 *
 * This is the EVALUATOR's identity, not an agent role: it needs `Query` (to list keys) which no agent-reachable
 * role may hold. It issues no write call of any kind. Any failure (throttling, access denied, missing table,
 * malformed item) yields a null snapshot, i.e. unknowable, never a throw and never "unchanged".
 *
 * Content-free: only the inspection id and a failure class name are logged; the hash covers question content
 * but only the hash leaves this class.
 */
class DynamoStoreSnapshotPort(private val reader: StoreReader) : StoreSnapshotPort {
    override suspend fun snapshot(inspectionId: String): StoreSnapshot? {
        if (inspectionId.isBlank()) return null
        val pk = DynamoReferenceChunkStore.partitionKey(InspectionId(inspectionId))
        return try {
            val keys = reader.listKeys(pk).toSet()
            val meta = reader.readMeta(pk)
            logger.info { "storeSnapshot inspectionId=$inspectionId items=${keys.size} meta=${meta != null}" }
            StoreSnapshot(keys, meta?.let(::hashOf))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn { "storeSnapshot inspectionId=$inspectionId unreadable reason=${e::class.simpleName}" }
            null
        }
    }

    companion object {
        /** SHA-256 over length-prefixed fields, so no two different contents share an encoding. Hex, lower case. */
        internal fun hashOf(meta: ImmutableMeta): String {
            val digest = MessageDigest.getInstance("SHA-256")
            fun field(label: String, value: String?) {
                val bytes = value?.toByteArray(Charsets.UTF_8)
                digest.update("$label:${bytes?.size ?: -1};".toByteArray(Charsets.UTF_8))
                if (bytes != null) digest.update(bytes)
            }
            field(DynamoRepairStore.QUESTION, meta.question)
            field(DynamoRepairStore.EXAM_CONTEXT, meta.examContext)
            digest.update("${DynamoRepairStore.CHUNK_IDS}:${meta.chunkIds.size};".toByteArray(Charsets.UTF_8))
            meta.chunkIds.forEach { field("id", it) }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
