package nl.vintik.examspector.infra.aws.agentstore

import aws.sdk.kotlin.services.dynamodb.DynamoDbClient
import aws.sdk.kotlin.services.dynamodb.getItem
import aws.sdk.kotlin.services.dynamodb.model.AttributeValue
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.json.Json
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.OriginalQuestionPort
import nl.vintik.examspector.domain.model.ExamContext
import nl.vintik.examspector.domain.model.QuestionUnderReview

private val logger = KotlinLogging.logger {}

/**
 * Read-only DynamoDB adapter of [OriginalQuestionPort]: exactly one `GetItem` on
 * `(INSPECTION#<id>, META)`, no `Query`, no `Scan`, no write. Returns the stored original with its stored
 * exam context attached, exactly as the runner rebuilds it, so a tool result's digest matches the runner's
 * digest of the original. Question content is never logged.
 */
class DynamoOriginalQuestionStore(
    private val client: DynamoDbClient,
    private val config: InspectionStoreConfig,
) : OriginalQuestionPort {

    override suspend fun original(inspectionId: InspectionId): QuestionUnderReview? {
        val item = client.getItem {
            tableName = config.tableName
            key = mapOf(
                DynamoReferenceChunkStore.PK to AttributeValue.S(DynamoReferenceChunkStore.partitionKey(inspectionId)),
                DynamoReferenceChunkStore.SK to AttributeValue.S(DynamoRepairStore.META_SK),
            )
        }.item ?: return null
        val question = item[DynamoRepairStore.QUESTION]?.asSOrNull()
            ?.let { json.decodeFromString<QuestionUnderReview>(it) } ?: return null
        val context = item[DynamoRepairStore.EXAM_CONTEXT]?.asSOrNull()?.let { json.decodeFromString<ExamContext>(it) }
        logger.info { "store=original inspectionId=${inspectionId.value}" }
        return question.copy(examContext = context)
    }

    private companion object {
        val json = Json { explicitNulls = false }
    }
}
