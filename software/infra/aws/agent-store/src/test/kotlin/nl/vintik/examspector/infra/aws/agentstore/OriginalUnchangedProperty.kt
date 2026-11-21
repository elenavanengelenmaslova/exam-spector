package nl.vintik.examspector.infra.aws.agentstore

import aws.sdk.kotlin.services.dynamodb.DynamoDbClient
import aws.sdk.kotlin.services.dynamodb.model.AttributeValue
import aws.sdk.kotlin.services.dynamodb.model.ConditionalCheckFailedException
import aws.sdk.kotlin.services.dynamodb.model.GetItemRequest
import aws.sdk.kotlin.services.dynamodb.model.GetItemResponse
import aws.sdk.kotlin.services.dynamodb.model.PutItemRequest
import aws.sdk.kotlin.services.dynamodb.model.PutItemResponse
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.domain.model.InspectionReport
import nl.vintik.examspector.agent.domain.model.RepairVerdict
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Property 11: The original comes back unchanged.
 *
 * For any valid question, after create, run and read-back through the report DTO, `original` equals the
 * submitted question, and a second create for the same id fails and leaves the first intact. The store is an
 * in-memory DynamoDB stand-in that honours `attribute_not_exists(pk)` and the keyed read and write.
 *
 * **Validates: Requirements 4.1, 4.2, 4.4**
 */
class OriginalUnchangedProperty {

    private val json = Json { encodeDefaults = true }
    private val config = InspectionStoreConfig("table-x", Duration.ofSeconds(60))
    private val clock = Clock.fixed(Instant.ofEpochSecond(1_000), ZoneOffset.UTC)

    private fun text(): Arbitrary<String> = Arbitraries.strings().ofMinLength(1).ofMaxLength(30)

    private fun option(): Arbitrary<QuestionOption> =
        Combinators.combine(text(), text(), Arbitraries.of(true, false), text().injectNull(0.3))
            .`as` { id, t, c, e -> QuestionOption(id, t, c, e) }

    @Provide
    fun questions(): Arbitrary<QuestionUnderReview> =
        Combinators.combine(
            text(),
            option().list().ofMinSize(2).ofMaxSize(6),
            Arbitraries.of(QuestionFormat.entries),
        ).`as` { stem, options, format -> QuestionUnderReview(stem, options, format) }

    /** A client whose items live in a map keyed by (pk, sk); create-once is enforced like DynamoDB does. */
    private fun inMemoryClient(): DynamoDbClient {
        val items = mutableMapOf<Pair<String, String>, Map<String, AttributeValue>>()
        val client = mockk<DynamoDbClient>()
        coEvery { client.putItem(any<PutItemRequest>()) } answers {
            val request = firstArg<PutItemRequest>()
            val item = request.item!!
            val key = item.getValue("pk").asS() to item.getValue("sk").asS()
            if (request.conditionExpression == "attribute_not_exists(pk)" && key in items) {
                throw ConditionalCheckFailedException { message = "exists" }
            }
            items[key] = item
            PutItemResponse { }
        }
        coEvery { client.getItem(any<GetItemRequest>()) } answers {
            val key = firstArg<GetItemRequest>().key!!
            GetItemResponse { item = items[key.getValue("pk").asS() to key.getValue("sk").asS()] }
        }
        return client
    }

    private fun report(original: QuestionUnderReview) =
        InspectionReport(verdict = RepairVerdict.REVIEW_ONLY, review = null, original = original)

    // Feature: 02-investigative-review-and-repair, Property 11: The original comes back unchanged
    @Property
    fun `Property 11 - the original comes back unchanged and a second create leaves it intact`(
        @ForAll("questions") first: QuestionUnderReview,
        @ForAll("questions") second: QuestionUnderReview,
    ) = runBlocking {
        val store = DynamoRepairStore(inMemoryClient(), config, clock)
        val id = InspectionId("A".repeat(22))

        store.create(Inspection(id, first), emptyList())

        // Read back through the report DTO, including its JSON round trip.
        val loaded = store.load(id)!!.inspection.question
        val dto = json.decodeFromString<InspectionReport>(json.encodeToString(report(loaded)))
        assertEquals(first, dto.original)

        // A second create for the same id fails, and the first stays intact.
        assertFailsWith<ConditionalCheckFailedException> { store.create(Inspection(id, second), emptyList()) }
        assertEquals(first, store.load(id)!!.inspection.question)
    }
}
