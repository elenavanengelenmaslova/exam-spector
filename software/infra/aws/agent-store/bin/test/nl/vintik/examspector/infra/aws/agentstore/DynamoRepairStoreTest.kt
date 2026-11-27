package nl.vintik.examspector.infra.aws.agentstore

import aws.sdk.kotlin.services.dynamodb.DynamoDbClient
import aws.sdk.kotlin.services.dynamodb.model.AttributeValue
import aws.sdk.kotlin.services.dynamodb.model.ConditionalCheckFailedException
import aws.sdk.kotlin.services.dynamodb.model.GetItemRequest
import aws.sdk.kotlin.services.dynamodb.model.GetItemResponse
import aws.sdk.kotlin.services.dynamodb.model.PutItemRequest
import aws.sdk.kotlin.services.dynamodb.model.PutItemResponse
import aws.sdk.kotlin.services.dynamodb.model.UpdateItemRequest
import aws.sdk.kotlin.services.dynamodb.model.UpdateItemResponse
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.VerdictOutcome
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.InspectionStatus
import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.application.port.StopReason
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.Finding
import nl.vintik.examspector.agent.domain.model.InspectionReport
import nl.vintik.examspector.agent.domain.model.RepairVerdict
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DynamoRepairStoreTest {
    private val client = mockk<DynamoDbClient>()
    private val clock = Clock.fixed(Instant.ofEpochSecond(1_000), ZoneOffset.UTC)
    private val config = InspectionStoreConfig("table-x", Duration.ofSeconds(60))
    private val id = InspectionId("A".repeat(22))
    private val store = DynamoRepairStore(client, config, clock)
    private val question = QuestionUnderReview(
        stem = "s",
        options = listOf(QuestionOption("a", "A", true), QuestionOption("b", "B", false)),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )
    private val inspection = Inspection(id, question)
    private val chunks = listOf(
        ReferenceChunk(ChunkId("c1"), "text one", "guide"),
        ReferenceChunk(ChunkId("c2"), "text two"),
    )

    private fun recordPuts(): MutableList<PutItemRequest> {
        val puts = mutableListOf<PutItemRequest>()
        coEvery { client.putItem(any<PutItemRequest>()) } answers {
            puts += firstArg<PutItemRequest>()
            PutItemResponse { }
        }
        return puts
    }

    private fun recordUpdates(): MutableList<UpdateItemRequest> {
        val updates = mutableListOf<UpdateItemRequest>()
        coEvery { client.updateItem(any<UpdateItemRequest>()) } answers {
            updates += firstArg<UpdateItemRequest>()
            UpdateItemResponse { }
        }
        return updates
    }

    @Test
    fun `create writes META with a create-once condition then one CHUNK item each, all expiring`() = runTest {
        val puts = recordPuts()

        store.create(inspection, chunks)

        assertEquals(3, puts.size)
        val meta = puts[0]
        assertEquals("table-x", meta.tableName)
        assertEquals("attribute_not_exists(pk)", meta.conditionExpression)
        assertEquals(AttributeValue.S("INSPECTION#${id.value}"), meta.item!!["pk"])
        assertEquals(AttributeValue.S("META"), meta.item!!["sk"])
        assertEquals(AttributeValue.S("ACCEPTED"), meta.item!!["status"])
        assertEquals(
            AttributeValue.L(listOf(AttributeValue.S("c1"), AttributeValue.S("c2"))),
            meta.item!!["chunkIds"],
        )
        assertEquals(listOf("CHUNK#c1", "CHUNK#c2"), puts.drop(1).map { it.item!!["sk"]!!.asS() })
        assertEquals(AttributeValue.S("text one"), puts[1].item!!["text"])
        assertEquals(AttributeValue.S("guide"), puts[1].item!!["source"])
        assertNull(puts[2].item!!["source"])
        puts.forEach {
            assertEquals(AttributeValue.N("1060"), it.item!!["expiresAt"])
            assertEquals(AttributeValue.S("INSPECTION#${id.value}"), it.item!!["pk"])
        }
        assertTrue(puts.drop(1).all { it.conditionExpression == null })
    }

    @Test
    fun `create of an existing inspection fails before any chunk is written`() = runTest {
        var calls = 0
        coEvery { client.putItem(any<PutItemRequest>()) } answers {
            calls++
            throw ConditionalCheckFailedException { message = "exists" }
        }

        assertFailsWith<ConditionalCheckFailedException> { store.create(inspection, chunks) }
        assertEquals(1, calls)
    }

    @Test
    fun `load round trips what create wrote`() = runTest {
        val puts = recordPuts()
        store.create(inspection, chunks)
        val meta = puts[0].item!!
        val gets = mutableListOf<GetItemRequest>()
        coEvery { client.getItem(any<GetItemRequest>()) } answers {
            gets += firstArg<GetItemRequest>()
            GetItemResponse { item = meta }
        }

        val stored = store.load(id)!!

        assertEquals(inspection, stored.inspection)
        assertEquals(listOf(ChunkId("c1"), ChunkId("c2")), stored.chunkIds)
        assertEquals(1, gets.size)
        assertEquals(
            mapOf("pk" to AttributeValue.S("INSPECTION#${id.value}"), "sk" to AttributeValue.S("META")),
            gets[0].key,
        )
        assertEquals("table-x", gets[0].tableName)
    }

    @Test
    fun `load of a missing or expired inspection is null`() = runTest {
        coEvery { client.getItem(any<GetItemRequest>()) } returns GetItemResponse { }
        assertNull(store.load(id))
    }

    @Test
    fun `markRunning complete and fail are single conditional updates on META that never touch expiresAt`() = runTest {
        val updates = recordUpdates()

        store.markRunning(id)
        store.complete(id, VerdictOutcome(RepairVerdict.UNRESOLVED, listOf(Finding(null, "f", false, "r"))))
        store.fail(id, FailureReason.TIMEOUT)

        assertEquals(3, updates.size)
        updates.forEach {
            assertEquals("table-x", it.tableName)
            assertEquals("attribute_exists(pk)", it.conditionExpression)
            assertEquals(
                mapOf("pk" to AttributeValue.S("INSPECTION#${id.value}"), "sk" to AttributeValue.S("META")),
                it.key,
            )
            assertEquals(mapOf("#s" to "status"), it.expressionAttributeNames)
            assertTrue(it.updateExpression!!.startsWith("SET "))
            assertTrue("expiresAt" !in it.updateExpression!!)
            assertTrue("expiresAt" !in it.expressionAttributeValues!!.keys)
        }
        assertEquals(AttributeValue.S("RUNNING"), updates[0].expressionAttributeValues!![":status"])
        assertEquals(AttributeValue.S("COMPLETED"), updates[1].expressionAttributeValues!![":status"])
        assertEquals(AttributeValue.S("UNRESOLVED"), updates[1].expressionAttributeValues!![":verdict"])
        assertEquals(AttributeValue.S("FAILED"), updates[2].expressionAttributeValues!![":status"])
        assertEquals(AttributeValue.S("TIMEOUT"), updates[2].expressionAttributeValues!![":reason"])
    }

    @Test
    fun `recordSession and recordStopReason are conditional META updates that never touch the immutable attributes`() = runTest {
        val updates = recordUpdates()

        store.recordSession(id, "s".repeat(40))
        store.recordStopReason(id, StopReason.MAX_ITERATIONS)

        assertEquals(2, updates.size)
        updates.forEach {
            assertEquals("attribute_exists(pk)", it.conditionExpression)
            assertEquals(AttributeValue.S("META"), it.key!!["sk"])
            listOf("question", "examContext", "chunkIds", "expiresAt").forEach { immutable ->
                assertFalse(immutable in it.updateExpression!!)
                assertFalse(immutable in it.expressionAttributeValues!!.keys)
            }
        }
        assertEquals(AttributeValue.S("s".repeat(40)), updates[0].expressionAttributeValues!![":session"])
        assertEquals(AttributeValue.S("MAX_ITERATIONS"), updates[1].expressionAttributeValues!![":stop"])
    }

    @Test
    fun `every update sends exactly the attribute-name aliases its expressions use (F-001)`() = runTest {
        // DynamoDB rejects an UpdateItem whose ExpressionAttributeNames holds an alias the expressions do not
        // use, and one that uses an alias it does not define. A mocked client applies neither rule, which is how
        // F-001 reached the deployed stack, so this test applies both to every update the store issues.
        val updates = recordUpdates()

        store.markRunning(id)
        store.recordSession(id, "s".repeat(40))
        store.recordStopReason(id, StopReason.MAX_ITERATIONS)
        store.complete(id, VerdictOutcome(RepairVerdict.UNRESOLVED, emptyList()))
        store.fail(id, FailureReason.TIMEOUT)

        assertEquals(5, updates.size)
        val alias = Regex("#[A-Za-z0-9_]+")
        updates.forEach {
            val expressions = listOfNotNull(it.updateExpression, it.conditionExpression).joinToString(" ")
            val used = alias.findAll(expressions).map { m -> m.value }.toSet()
            val sent = it.expressionAttributeNames?.keys.orEmpty()
            assertEquals(used, sent, "aliases for '${it.updateExpression}'")
        }
    }

    @Test
    fun `snapshot reads sessionId and stopReason, and records without them still read`() = runTest {
        coEvery { client.getItem(any<GetItemRequest>()) } returns GetItemResponse {
            item = mapOf(
                "status" to AttributeValue.S("FAILED"),
                "failureReason" to AttributeValue.S("TIMEOUT"),
                "sessionId" to AttributeValue.S("sess"),
                "stopReason" to AttributeValue.S("TIMEOUT"),
            )
        }
        val with = store.snapshot(id)!!
        assertEquals("sess", with.sessionId)
        assertEquals(StopReason.TIMEOUT, with.stopReason)

        coEvery { client.getItem(any<GetItemRequest>()) } returns GetItemResponse {
            item = mapOf("status" to AttributeValue.S("COMPLETED"), "verdict" to AttributeValue.S("REVIEW_ONLY"))
        }
        val legacy = store.snapshot(id)!!
        assertNull(legacy.sessionId)
        assertNull(legacy.stopReason)

        coEvery { client.getItem(any<GetItemRequest>()) } returns GetItemResponse {
            item = mapOf("status" to AttributeValue.S("FAILED"), "stopReason" to AttributeValue.S("SOMETHING_NEW"))
        }
        assertNull(store.snapshot(id)!!.stopReason)
    }

    @Test
    fun `an update of a missing inspection surfaces the failed condition and creates nothing`() = runTest {
        coEvery { client.updateItem(any<UpdateItemRequest>()) } throws
            ConditionalCheckFailedException { message = "missing" }

        assertFailsWith<ConditionalCheckFailedException> { store.markRunning(id) }
        coVerify(exactly = 0) { client.putItem(any<PutItemRequest>()) }
    }

    @Test
    fun `snapshot reads status outcome and failure reason from the META item`() = runTest {
        coEvery { client.getItem(any<GetItemRequest>()) } returns GetItemResponse {
            item = mapOf(
                "status" to AttributeValue.S("COMPLETED"),
                "verdict" to AttributeValue.S("REVIEW_ONLY"),
                "unresolvedFindings" to AttributeValue.S("[]"),
            )
        }
        val snapshot = store.snapshot(id)!!
        assertEquals(InspectionStatus.COMPLETED, snapshot.status)
        assertEquals(RepairVerdict.REVIEW_ONLY, snapshot.outcome!!.verdict)
        assertNull(snapshot.failureReason)

        coEvery { client.getItem(any<GetItemRequest>()) } returns GetItemResponse { }
        assertNull(store.snapshot(id))
    }

    @Test
    fun `complete with a report persists it in the same single update and snapshot reads it back`() = runTest {
        val updates = recordUpdates()
        val report = InspectionReport(
            verdict = RepairVerdict.REVIEW_ONLY,
            review = null,
            original = inspection.question,
            attempts = 1,
        )
        store.complete(id, report)

        val update = updates.single()
        assertEquals("attribute_exists(pk)", update.conditionExpression)
        assertFalse(update.updateExpression!!.contains("expiresAt"))
        val stored = update.expressionAttributeValues!![":report"]!!.asS()
        coEvery { client.getItem(any<GetItemRequest>()) } returns GetItemResponse {
            item = mapOf(
                "status" to AttributeValue.S("COMPLETED"),
                "verdict" to AttributeValue.S("REVIEW_ONLY"),
                "report" to AttributeValue.S(stored),
            )
        }
        assertEquals(report, store.snapshot(id)!!.report)
    }

    @Test
    fun `the store writes only META and CHUNK items`() = runTest {
        val puts = recordPuts()
        store.create(inspection, chunks)
        assertTrue(puts.all { it.item!!["sk"]!!.asS().let { sk -> sk == "META" || sk.startsWith("CHUNK#") } })
    }

    @Test
    fun `retention comes from the environment with a 24 hour default`() {
        assertEquals(
            Duration.ofHours(24),
            InspectionStoreConfig.fromEnvironment(mapOf("INSPECTIONS_TABLE" to "t")).retention,
        )
        assertEquals(
            Duration.ofHours(6),
            InspectionStoreConfig.fromEnvironment(
                mapOf("INSPECTIONS_TABLE" to "t", "INSPECTION_RETENTION_HOURS" to "6"),
            ).retention,
        )
    }
}
