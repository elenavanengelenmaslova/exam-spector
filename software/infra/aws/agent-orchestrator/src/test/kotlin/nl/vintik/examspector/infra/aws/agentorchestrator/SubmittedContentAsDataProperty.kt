package nl.vintik.examspector.infra.aws.agentorchestrator

import aws.sdk.kotlin.services.bedrockagentcore.BedrockAgentCoreClient
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlock
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessConversationRole
import aws.sdk.kotlin.services.bedrockagentcore.model.InvokeHarnessRequest
import aws.sdk.kotlin.services.bedrockagentcore.model.InvokeHarnessResponse
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import net.jqwik.api.Tag
import nl.vintik.examspector.agent.application.port.AgentSession
import nl.vintik.examspector.agent.application.port.AgentTranscript
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.application.port.StopReason
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Feature: investigative-review-and-repair, Property 3: Submitted content travels only as data.
 *
 * For any request, the Harness user message contains the Inspection_Id and every Chunk_Id and no chunk text,
 * and the system prompt is identical for every request. The system prompt is owned by the harness resource:
 * the adapter never sets `systemPrompt`, so it is `null` (identical) on every invocation, and the message
 * list is exactly one user message.
 *
 * Runs the real `AgentRequestBuilder` and `HarnessAgentAdapter` against a mocked SDK client that captures
 * the `InvokeHarnessRequest`. No AWS, no model.
 *
 * **Validates: Requirements 1.7, 1.8, 7.1, 7.2, 18.1**
 */
@Tag("Property 3")
class SubmittedContentAsDataProperty {

    private val config = HarnessConfig("arn:harness", "ep", 5, 100, 60)

    /** One generated request: ids, question text, and chunks whose text carries a unique sentinel. */
    data class Scenario(
        val inspectionId: String,
        val stem: String,
        val chunks: List<ReferenceChunk>,
    )

    private fun invoke(scenario: Scenario): InvokeHarnessRequest {
        val captured = mutableListOf<InvokeHarnessRequest>()
        val client = mockk<BedrockAgentCoreClient>()
        coEvery {
            client.invokeHarness(any(), any<suspend (InvokeHarnessResponse) -> AgentTranscript>())
        } coAnswers {
            captured += firstArg<InvokeHarnessRequest>()
            AgentTranscript(emptyList(), StopReason.END_TURN)
        }
        val id = InspectionId(scenario.inspectionId)
        val question = QuestionUnderReview(
            stem = scenario.stem,
            options = listOf(QuestionOption("a", "Option A", true), QuestionOption("b", "Option B", false)),
            format = QuestionFormat.MULTIPLE_CHOICE,
        )
        // Chunk text exists only in the stored chunks; the request is built from the ids alone.
        val request = AgentRequestBuilder(config).build(
            Inspection(id, question),
            scenario.chunks.map(ReferenceChunk::chunkId),
        )
        runBlocking {
            HarnessAgentAdapter(client, config).run(AgentSession(id, "s".repeat(40)), request)
        }
        return captured.single()
    }

    @Property(tries = 200)
    fun `Property 3 user message carries ids and never chunk text`(@ForAll("scenarios") scenario: Scenario) {
        val request = invoke(scenario)

        val message = request.messages!!.single()
        assertEquals(HarnessConversationRole.User, message.role)
        val text = (message.content!!.single() as HarnessContentBlock.Text).value

        assertTrue(text.contains(scenario.inspectionId), "user message must carry the Inspection_Id")
        val parsed = Json.parseToJsonElement(text).jsonObject
        assertEquals(scenario.inspectionId, parsed.getValue("inspectionId").jsonPrimitive.content)
        assertEquals(
            scenario.chunks.map { it.chunkId.value },
            parsed.getValue("chunkIds").jsonArray.map { it.jsonPrimitive.content },
        )
        scenario.chunks.forEach {
            assertTrue(text.contains(it.chunkId.value), "every Chunk_Id must be present")
            assertFalse(text.contains(it.text), "chunk text must never reach the harness")
        }
    }

    @Property(tries = 100)
    fun `Property 3 system prompt is identical for every request`(
        @ForAll("scenarios") first: Scenario,
        @ForAll("scenarios") second: Scenario,
    ) {
        val a = invoke(first)
        val b = invoke(second)
        assertNull(a.systemPrompt, "the adapter must not set a per-request system prompt")
        assertEquals(a.systemPrompt, b.systemPrompt)
        assertNull(b.systemPrompt)
    }

    // ---- generators ---------------------------------------------------------------------------------------

    @Provide
    fun scenarios(): Arbitrary<Scenario> {
        val inspectionId = Arbitraries.strings().alpha().numeric().ofLength(32)
        val stem = Arbitraries.strings().alpha().numeric().withChars(' ').ofMinLength(1).ofMaxLength(60)
            .filter { it.isNotBlank() }
        val chunks = Arbitraries.integers().between(0, 20).flatMap { size ->
            Arbitraries.strings().withCharRange('a', 'z').withCharRange('0', '9').withChars('.', '_', '-')
                .ofMinLength(1).ofMaxLength(24)
                .list().ofSize(size).uniqueElements()
                .flatMap { ids ->
                    Arbitraries.strings().alpha().numeric().ofMinLength(12).ofMaxLength(60)
                        .list().ofSize(size).uniqueElements()
                        .map { bodies ->
                            // '~' is outside the id and stem alphabets, so the sentinel cannot occur elsewhere.
                            ids.indices.map { i -> ReferenceChunk(ChunkId(ids[i]), "TXT~${bodies[i]}~$i") }
                        }
                }
        }
        return Combinators.combine(inspectionId, stem, chunks).`as`(::Scenario)
    }
}
