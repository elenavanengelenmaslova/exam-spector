package nl.vintik.examspector.infra.aws.agentstore

import aws.sdk.kotlin.services.dynamodb.DynamoDbClient
import aws.sdk.kotlin.services.dynamodb.model.AttributeValue
import aws.sdk.kotlin.services.dynamodb.model.GetItemRequest
import aws.sdk.kotlin.services.dynamodb.model.GetItemResponse
import aws.sdk.kotlin.services.dynamodb.model.PutItemRequest
import aws.sdk.kotlin.services.dynamodb.model.PutItemResponse
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.domain.model.ChunkId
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
import kotlin.test.assertNull

class DynamoReferenceChunkStoreTest {
    private val client = mockk<DynamoDbClient>()
    private val clock = Clock.fixed(Instant.ofEpochSecond(1_000), ZoneOffset.UTC)
    private val config = InspectionStoreConfig("table-x", Duration.ofSeconds(60))
    private val store = DynamoReferenceChunkStore(client, config, clock)
    private val id = InspectionId("A".repeat(22))

    @Test
    fun `chunk performs exactly one GetItem on the composite key and nothing else`() = runTest {
        val request = slot<GetItemRequest>()
        coEvery { client.getItem(capture(request)) } returns GetItemResponse {
            item = mapOf(
                "text" to AttributeValue.S("hello"),
                "source" to AttributeValue.S("guide"),
            )
        }
        val chunk = store.chunk(id, ChunkId("c1"))
        assertEquals(ReferenceChunk(ChunkId("c1"), "hello", "guide"), chunk)
        assertEquals("table-x", request.captured.tableName)
        assertEquals(
            mapOf("pk" to AttributeValue.S("INSPECTION#${id.value}"), "sk" to AttributeValue.S("CHUNK#c1")),
            request.captured.key,
        )
        coVerify(exactly = 1) { client.getItem(any<GetItemRequest>()) }
        // The client is a strict mock: any Query/Scan/Put call would have thrown.
        coVerify(exactly = 0) { client.putItem(any<PutItemRequest>()) }
    }

    @Test
    fun `absent item returns null`() = runTest {
        coEvery { client.getItem(any<GetItemRequest>()) } returns GetItemResponse { }
        assertNull(store.chunk(id, ChunkId("nope")))
    }

    @Test
    fun `corrupt item without text fails rather than returning content`() = runTest {
        coEvery { client.getItem(any<GetItemRequest>()) } returns GetItemResponse {
            item = mapOf("pk" to AttributeValue.S("x"))
        }
        assertFailsWith<IllegalStateException> { store.chunk(id, ChunkId("c1")) }
    }

    @Test
    fun `create writes meta and chunk items under the inspection key with expiresAt`() = runTest {
        val puts = mutableListOf<PutItemRequest>()
        coEvery { client.putItem(capture(puts)) } returns PutItemResponse { }
        val question = QuestionUnderReview(
            stem = "s",
            options = listOf(QuestionOption("A", "a", true), QuestionOption("B", "b", false)),
            format = QuestionFormat.MULTIPLE_CHOICE,
        )
        store.create(Inspection(id, question), listOf(ReferenceChunk(ChunkId("c1"), "text")))
        assertEquals(2, puts.size)
        puts.forEach {
            assertEquals("INSPECTION#${id.value}", (it.item!!["pk"] as AttributeValue.S).value)
            assertEquals(AttributeValue.N("1060"), it.item!!["expiresAt"])
        }
        assertEquals(setOf("META", "CHUNK#c1"), puts.map { (it.item!!["sk"] as AttributeValue.S).value }.toSet())
        // Routed through the store's create-once: META is conditional, so a duplicate create cannot overwrite.
        assertEquals("attribute_not_exists(pk)", puts.single { (it.item!!["sk"] as AttributeValue.S).value == "META" }.conditionExpression)
    }

    @Test
    fun `config reads the table name from INSPECTIONS_TABLE`() {
        assertEquals("t", InspectionStoreConfig.fromEnvironment(mapOf("INSPECTIONS_TABLE" to "t")).tableName)
        assertFailsWith<IllegalArgumentException> { InspectionStoreConfig.fromEnvironment(emptyMap()) }
    }
}
