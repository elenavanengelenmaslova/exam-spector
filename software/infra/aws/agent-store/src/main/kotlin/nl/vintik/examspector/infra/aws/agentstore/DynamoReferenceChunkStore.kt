package nl.vintik.examspector.infra.aws.agentstore

import aws.sdk.kotlin.services.dynamodb.DynamoDbClient
import aws.sdk.kotlin.services.dynamodb.getItem
import aws.sdk.kotlin.services.dynamodb.model.AttributeValue
import io.github.oshai.kotlinlogging.KotlinLogging
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.application.port.ReferenceChunkPort
import nl.vintik.examspector.agent.domain.model.ChunkId
import java.time.Clock

private val logger = KotlinLogging.logger {}

/**
 * DynamoDB adapter of [ReferenceChunkPort] over the single Inspection_Store table.
 *
 * Key layout: `pk = INSPECTION#<inspectionId>`, `sk = CHUNK#<chunkId>`; every item carries `expiresAt`
 * (epoch seconds, the table's TTL attribute).
 *
 * [chunk] performs exactly one `GetItem` on the composite key. It never issues `Query` or `Scan`, so
 * there is no enumeration path, and a missing item is returned as `null`, indistinguishable from an
 * out-of-scope one (Req 6.3-6.5, 6.15). Chunk text is never logged.
 */
class DynamoReferenceChunkStore(
    private val client: DynamoDbClient,
    private val config: InspectionStoreConfig,
    private val clock: Clock = Clock.systemUTC(),
) : ReferenceChunkPort {

    /** Delegates to the store's conditional create-once, so there is a single write path for META. */
    override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) =
        DynamoRepairStore(client, config, clock).create(inspection, chunks)

    override suspend fun chunk(inspectionId: InspectionId, chunkId: ChunkId): ReferenceChunk? {
        val item = client.getItem {
            tableName = config.tableName
            key = mapOf(
                PK to AttributeValue.S(partitionKey(inspectionId)),
                SK to AttributeValue.S(chunkSortKey(chunkId)),
            )
        }.item ?: return null
        val text = checkNotNull(item[TEXT]?.asSOrNull()) { "Stored chunk item has no text attribute." }
        return ReferenceChunk(chunkId = chunkId, text = text, source = item[SOURCE]?.asSOrNull())
    }

    companion object {
        const val PK = "pk"
        const val SK = "sk"
        const val EXPIRES_AT = "expiresAt"
        private const val TEXT = "text"
        private const val SOURCE = "source"

        fun partitionKey(id: InspectionId): String = "INSPECTION#${id.value}"
        fun chunkSortKey(id: ChunkId): String = "CHUNK#${id.value}"
    }
}
