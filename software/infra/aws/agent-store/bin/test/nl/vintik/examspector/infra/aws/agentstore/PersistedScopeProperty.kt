package nl.vintik.examspector.infra.aws.agentstore

import aws.sdk.kotlin.services.dynamodb.DynamoDbClient
import aws.sdk.kotlin.services.dynamodb.model.AttributeValue
import aws.sdk.kotlin.services.dynamodb.model.PutItemRequest
import aws.sdk.kotlin.services.dynamodb.model.PutItemResponse
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.Tag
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
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PersistedScopeProperty {
    private val now = Instant.ofEpochSecond(1_000)
    private val retention = Duration.ofSeconds(60)
    private val question = QuestionUnderReview(
        stem = "s",
        options = listOf(QuestionOption("a", "A", true), QuestionOption("b", "B", false)),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )

    @Provide
    fun chunkLists(): Arbitrary<List<ReferenceChunk>> {
        val id = Arbitraries.strings().alpha().numeric().withChars('-', '_').ofMinLength(1).ofMaxLength(24)
        val text = Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(40)
        val source = Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(12).injectNull(0.3)
        return Arbitraries.maps(id, text).ofMinSize(0).ofMaxSize(8).flatMap { m ->
            source.list().ofSize(m.size).map { sources ->
                m.entries.zip(sources).map { (e, s) -> ReferenceChunk(ChunkId(e.key), e.value, s) }
            }
        }
    }

    /**
     * Property 2: Persisted scope equals supplied scope, and every item expires.
     * **Validates: Requirements 1.5, 1.6, 11.5**
     */
    @Tag("Property 2")
    @Property(tries = 100)
    fun `stored chunk ids equal supplied ids and every stored item carries expiresAt`(
        @ForAll("chunkLists") chunks: List<ReferenceChunk>,
    ) {
        val puts = mutableListOf<PutItemRequest>()
        val client = mockk<DynamoDbClient>()
        coEvery { client.putItem(any<PutItemRequest>()) } answers {
            puts += firstArg<PutItemRequest>()
            PutItemResponse { }
        }
        val store = DynamoRepairStore(client, InspectionStoreConfig("t", retention), Clock.fixed(now, ZoneOffset.UTC))
        val id = InspectionId("A".repeat(22))

        runBlocking { store.create(Inspection(id, question), chunks) }

        val supplied = chunks.map { it.chunkId.value }
        val chunkItems = puts.filter { it.item!!["sk"]!!.asS().startsWith("CHUNK#") }
        assertEquals(supplied, chunkItems.map { it.item!!["sk"]!!.asS().removePrefix("CHUNK#") })
        val meta = puts.single { it.item!!["sk"]!!.asS() == "META" }
        assertEquals(supplied, meta.item!!["chunkIds"]!!.asL().map { it.asS() })
        assertEquals(chunks.size + 1, puts.size)
        val expected = AttributeValue.N(now.plus(retention).epochSecond.toString())
        assertTrue(puts.all { it.item!!["expiresAt"] == expected })
    }
}
