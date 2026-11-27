package nl.vintik.examspector.infra.aws.evalaws.store

import aws.sdk.kotlin.services.dynamodb.DynamoDbClient
import aws.sdk.kotlin.services.dynamodb.getItem
import aws.sdk.kotlin.services.dynamodb.model.AttributeValue
import aws.sdk.kotlin.services.dynamodb.query
import nl.vintik.examspector.eval.store.StoreItemKey
import nl.vintik.examspector.infra.aws.agentstore.DynamoReferenceChunkStore
import nl.vintik.examspector.infra.aws.agentstore.DynamoRepairStore

/**
 * [StoreReader] over the real DynamoDB client. Exactly two operations, both reads: `Query` on the partition
 * (projecting the two key attributes only) and `GetItem` on `META` (projecting the immutable attributes only).
 * Both are strongly consistent so a snapshot taken right after a run sees the run's writes.
 */
class DynamoStoreReader(
    private val client: DynamoDbClient,
    private val tableName: String,
) : StoreReader {
    init {
        require(tableName.isNotBlank()) { "tableName must not be blank" }
    }

    override suspend fun listKeys(pk: String): List<StoreItemKey> {
        val keys = mutableListOf<StoreItemKey>()
        var start: Map<String, AttributeValue>? = null
        do {
            val response = client.query {
                tableName = this@DynamoStoreReader.tableName
                keyConditionExpression = "#pk = :pk"
                expressionAttributeNames = mapOf("#pk" to PK, "#sk" to SK)
                expressionAttributeValues = mapOf(":pk" to AttributeValue.S(pk))
                projectionExpression = "#pk, #sk"
                consistentRead = true
                exclusiveStartKey = start
            }
            response.items.orEmpty().forEach { item ->
                val itemPk = item[PK]?.asSOrNull()
                val itemSk = item[SK]?.asSOrNull()
                if (itemPk != null && itemSk != null) keys += StoreItemKey(itemPk, itemSk)
            }
            start = response.lastEvaluatedKey?.takeIf { it.isNotEmpty() }
        } while (start != null)
        return keys
    }

    override suspend fun readMeta(pk: String): ImmutableMeta? {
        val item = client.getItem {
            tableName = this@DynamoStoreReader.tableName
            key = mapOf(PK to AttributeValue.S(pk), SK to AttributeValue.S(DynamoRepairStore.META_SK))
            projectionExpression = "#q, #c, #ids"
            expressionAttributeNames = mapOf(
                "#q" to DynamoRepairStore.QUESTION,
                "#c" to DynamoRepairStore.EXAM_CONTEXT,
                "#ids" to DynamoRepairStore.CHUNK_IDS,
            )
            consistentRead = true
        }.item?.takeIf { it.isNotEmpty() } ?: return null
        return ImmutableMeta(
            question = item[DynamoRepairStore.QUESTION]?.asSOrNull(),
            examContext = item[DynamoRepairStore.EXAM_CONTEXT]?.asSOrNull(),
            chunkIds = item[DynamoRepairStore.CHUNK_IDS]?.asLOrNull().orEmpty().mapNotNull { it.asSOrNull() },
        )
    }

    private companion object {
        const val PK = DynamoReferenceChunkStore.PK
        const val SK = DynamoReferenceChunkStore.SK
    }
}
