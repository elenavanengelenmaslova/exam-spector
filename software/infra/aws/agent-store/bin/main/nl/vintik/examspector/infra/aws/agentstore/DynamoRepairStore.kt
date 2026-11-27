package nl.vintik.examspector.infra.aws.agentstore

import aws.sdk.kotlin.services.dynamodb.DynamoDbClient
import aws.sdk.kotlin.services.dynamodb.getItem
import aws.sdk.kotlin.services.dynamodb.model.AttributeValue
import aws.sdk.kotlin.services.dynamodb.putItem
import aws.sdk.kotlin.services.dynamodb.updateItem
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.VerdictOutcome
import kotlinx.serialization.decodeFromString
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.StopReason
import nl.vintik.examspector.agent.application.port.StoredInspection
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.domain.model.ExamContext
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.agent.application.port.InspectionSnapshot
import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.application.port.InspectionStatus
import nl.vintik.examspector.agent.application.port.RepairStorePort
import nl.vintik.examspector.agent.domain.model.Finding
import nl.vintik.examspector.agent.domain.model.InspectionReport
import nl.vintik.examspector.agent.domain.model.RepairVerdict
import java.time.Clock

private val logger = KotlinLogging.logger {}

/**
 * DynamoDB adapter of [RepairStorePort]. Only two item kinds exist, both under `pk = INSPECTION#<id>`, and
 * every item carries `expiresAt`: `META` and `CHUNK#<chunkId>`.
 *
 * [create] is a create-once `PutItem` on META (`attribute_not_exists(pk)`) followed by one `PutItem` per chunk,
 * so a duplicate create fails before any chunk is written. [load] and [snapshot] are one `GetItem` on META.
 * [markRunning], [complete] and [fail] are one conditional `UpdateItem` on META each: `attribute_exists(pk)`
 * means an update can never create an inspection, and `expiresAt` is never touched, so the expiry set at
 * creation stays in force. Question, chunk and finding content is never logged.
 */
class DynamoRepairStore(
    private val client: DynamoDbClient,
    private val config: InspectionStoreConfig,
    private val clock: Clock = Clock.systemUTC(),
) : RepairStorePort {

    override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) {
        val now = clock.instant()
        val expiresAt = AttributeValue.N(now.plus(config.retention).epochSecond.toString())
        val pk = AttributeValue.S(DynamoReferenceChunkStore.partitionKey(inspection.id))
        client.putItem {
            tableName = config.tableName
            conditionExpression = "attribute_not_exists(${DynamoReferenceChunkStore.PK})"
            item = buildMap {
                put(DynamoReferenceChunkStore.PK, pk)
                put(DynamoReferenceChunkStore.SK, AttributeValue.S(META_SK))
                put(STATUS, AttributeValue.S(inspection.status.name))
                put(CREATED_AT, AttributeValue.N(now.epochSecond.toString()))
                put(QUESTION, AttributeValue.S(json.encodeToString(inspection.question)))
                inspection.examContext?.let { put(EXAM_CONTEXT, AttributeValue.S(json.encodeToString(it))) }
                put(CHUNK_IDS, AttributeValue.L(chunks.map { AttributeValue.S(it.chunkId.value) }))
                put(DynamoReferenceChunkStore.EXPIRES_AT, expiresAt)
            }
        }
        chunks.forEach { chunk ->
            client.putItem {
                tableName = config.tableName
                item = buildMap {
                    put(DynamoReferenceChunkStore.PK, pk)
                    put(DynamoReferenceChunkStore.SK, AttributeValue.S(DynamoReferenceChunkStore.chunkSortKey(chunk.chunkId)))
                    put(TEXT, AttributeValue.S(chunk.text))
                    chunk.source?.let { put(SOURCE, AttributeValue.S(it)) }
                    put(DynamoReferenceChunkStore.EXPIRES_AT, expiresAt)
                }
            }
        }
        logger.info { "store=create inspectionId=${inspection.id.value} chunks=${chunks.size}" }
    }

    override suspend fun snapshot(inspectionId: InspectionId): InspectionSnapshot? {
        val item = client.getItem {
            tableName = config.tableName
            key = metaKey(inspectionId)
        }.item ?: return null
        val status = item[STATUS]?.asSOrNull()?.let(InspectionStatus::valueOf) ?: return null
        val outcome = item[VERDICT]?.asSOrNull()?.let { verdict ->
            val findings = item[FINDINGS]?.asSOrNull()?.let { json.decodeFromString(findingsSerializer, it) }.orEmpty()
            VerdictOutcome(RepairVerdict.valueOf(verdict), findings)
        }
        val reason = item[FAILURE_REASON]?.asSOrNull()?.let(FailureReason::valueOf)
        val report = item[REPORT]?.asSOrNull()?.let { json.decodeFromString<InspectionReport>(it) }
        // Both are absent on records written before they existed: read as null, never an error.
        val sessionId = item[SESSION_ID]?.asSOrNull()
        val stopReason = item[STOP_REASON]?.asSOrNull()?.let { runCatching { StopReason.valueOf(it) }.getOrNull() }
        return InspectionSnapshot(status, outcome, reason, report, sessionId, stopReason)
    }

    override suspend fun load(inspectionId: InspectionId): StoredInspection? {
        val item = client.getItem {
            tableName = config.tableName
            key = metaKey(inspectionId)
        }.item ?: return null
        val question = item[QUESTION]?.asSOrNull()?.let { json.decodeFromString<QuestionUnderReview>(it) } ?: return null
        val context = item[EXAM_CONTEXT]?.asSOrNull()?.let { json.decodeFromString<ExamContext>(it) }
        val status = item[STATUS]?.asSOrNull()?.let(InspectionStatus::valueOf) ?: return null
        val chunkIds = item[CHUNK_IDS]?.asLOrNull().orEmpty().mapNotNull { it.asSOrNull() }.map(::ChunkId)
        logger.info { "store=load inspectionId=${inspectionId.value} chunks=${chunkIds.size}" }
        return StoredInspection(Inspection(inspectionId, question, context, status), chunkIds)
    }

    override suspend fun markRunning(inspectionId: InspectionId) {
        updateMeta(
            inspectionId,
            setExpression = "#s = :status",
            values = mapOf(":status" to AttributeValue.S(InspectionStatus.RUNNING.name)),
        )
        logger.info { "store=markRunning inspectionId=${inspectionId.value}" }
    }

    override suspend fun recordSession(inspectionId: InspectionId, sessionId: String) {
        updateMeta(inspectionId, setExpression = "$SESSION_ID = :session", values = mapOf(":session" to AttributeValue.S(sessionId)))
        logger.info { "store=recordSession inspectionId=${inspectionId.value}" }
    }

    override suspend fun recordStopReason(inspectionId: InspectionId, stopReason: StopReason) {
        updateMeta(
            inspectionId,
            setExpression = "$STOP_REASON = :stop",
            values = mapOf(":stop" to AttributeValue.S(stopReason.name)),
        )
        logger.info { "store=recordStopReason inspectionId=${inspectionId.value} stopReason=${stopReason.name}" }
    }

    override suspend fun complete(inspectionId: InspectionId, outcome: VerdictOutcome) {
        updateMeta(
            inspectionId,
            setExpression = "#s = :status, $VERDICT = :verdict, $FINDINGS = :findings",
            values = mapOf(
                ":status" to AttributeValue.S(InspectionStatus.COMPLETED.name),
                ":verdict" to AttributeValue.S(outcome.verdict.name),
                ":findings" to AttributeValue.S(json.encodeToString(findingsSerializer, outcome.unresolvedFindings)),
            ),
        )
        logger.info { "store=complete inspectionId=${inspectionId.value} verdict=${outcome.verdict.name}" }
    }

    override suspend fun complete(inspectionId: InspectionId, report: InspectionReport) {
        updateMeta(
            inspectionId,
            setExpression = "#s = :status, $VERDICT = :verdict, $FINDINGS = :findings, $REPORT = :report",
            values = mapOf(
                ":status" to AttributeValue.S(InspectionStatus.COMPLETED.name),
                ":verdict" to AttributeValue.S(report.verdict.name),
                ":findings" to AttributeValue.S(json.encodeToString(findingsSerializer, report.unresolvedFindings)),
                ":report" to AttributeValue.S(json.encodeToString(report)),
            ),
        )
        logger.info { "store=complete inspectionId=${inspectionId.value} verdict=${report.verdict.name}" }
    }

    override suspend fun fail(inspectionId: InspectionId, reason: FailureReason) {
        updateMeta(
            inspectionId,
            setExpression = "#s = :status, $FAILURE_REASON = :reason",
            values = mapOf(
                ":status" to AttributeValue.S(InspectionStatus.FAILED.name),
                ":reason" to AttributeValue.S(reason.name),
            ),
        )
        logger.info { "store=fail inspectionId=${inspectionId.value} reason=${reason.name}" }
    }

    private suspend fun updateMeta(
        inspectionId: InspectionId,
        setExpression: String,
        values: Map<String, AttributeValue>,
    ) {
        client.updateItem {
            tableName = config.tableName
            key = metaKey(inspectionId)
            // "status" is a DynamoDB reserved word, hence the #s alias. DynamoDB rejects an
            // ExpressionAttributeNames entry the expression does not use (failure F-001), so the alias
            // is sent only by the updates that reference it.
            updateExpression = "SET $setExpression"
            conditionExpression = "attribute_exists(${DynamoReferenceChunkStore.PK})"
            if (STATUS_ALIAS in setExpression) {
                expressionAttributeNames = mapOf(STATUS_ALIAS to STATUS)
            }
            expressionAttributeValues = values
        }
    }

    private fun metaKey(inspectionId: InspectionId) = mapOf(
        DynamoReferenceChunkStore.PK to AttributeValue.S(DynamoReferenceChunkStore.partitionKey(inspectionId)),
        DynamoReferenceChunkStore.SK to AttributeValue.S(META_SK),
    )

    companion object {
        const val META_SK = "META"
        private const val STATUS = "status"
        private const val STATUS_ALIAS = "#s"
        private const val CREATED_AT = "createdAt"
        private const val TEXT = "text"
        private const val SOURCE = "source"
        const val QUESTION = "question"
        const val EXAM_CONTEXT = "examContext"
        const val CHUNK_IDS = "chunkIds"
        private const val VERDICT = "verdict"
        private const val FINDINGS = "unresolvedFindings"
        private const val REPORT = "report"
        private const val FAILURE_REASON = "failureReason"
        private const val SESSION_ID = "sessionId"
        private const val STOP_REASON = "stopReason"
        private val json = Json { explicitNulls = false }
        private val findingsSerializer = ListSerializer(Finding.serializer())
    }
}
