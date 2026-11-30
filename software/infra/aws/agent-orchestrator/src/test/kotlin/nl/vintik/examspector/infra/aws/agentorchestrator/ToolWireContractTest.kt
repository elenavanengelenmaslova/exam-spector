package nl.vintik.examspector.infra.aws.agentorchestrator

import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlockDelta
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlockDeltaEvent
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlockStart
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessContentBlockStartEvent
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessToolResultBlockDelta
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessToolResultBlockStart
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessToolUseBlockDelta
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessToolUseBlockStart
import aws.sdk.kotlin.services.bedrockagentcore.model.HarnessToolUseStatus
import aws.sdk.kotlin.services.bedrockagentcore.model.InvokeHarnessStreamOutput
import aws.smithy.kotlin.runtime.content.Document
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.ObservedToolBody
import nl.vintik.examspector.agent.application.decision.ReportAssembler
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.agent.application.decision.ToolPayload
import nl.vintik.examspector.agent.application.decision.ToolResult
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.ReferenceChunk
import nl.vintik.examspector.agent.application.port.OriginalQuestionPort
import nl.vintik.examspector.agent.application.port.ReferenceChunkPort
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.EvidenceCitation
import nl.vintik.examspector.agent.domain.model.ProposalId
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.agent.domain.model.RepairVerdict
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.application.usecase.ReviewQuestionUseCase
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict
import nl.vintik.examspector.infra.aws.agenttools.tool.FetchReferenceChunkHandler
import nl.vintik.examspector.infra.aws.agenttools.tool.RevalidateCorrectedQuestionHandler
import nl.vintik.examspector.infra.aws.agenttools.tool.ReviewQuestionHandler
import nl.vintik.examspector.infra.aws.agenttools.tool.ValidateQuestionStructureHandler
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * F-003 wire contract. Every tool output here is produced by the tools' own encoding (`ToolHandler.encode`
 * through the four real handlers, with fakes for the review use case and the chunk store) and fed to the
 * runner's [HarnessStreamReducer] the way the Harness stream delivers it: as a text tool-result delta, as a
 * json delta, and (text only) inside an MCP content wrapper. The tools and the reducer were each tested
 * against hand-built bodies before; this is the one place they meet. No model, no AWS.
 */
class ToolWireContractTest {
    private val inspectionId = "I".repeat(22)
    private val chunkText = "CHUNK-TEXT-SENTINEL"

    private val original = QuestionUnderReview(
        stem = "Which AWS service provides object storage?",
        options = listOf(
            QuestionOption("a", "Amazon EC2", isCorrect = true),
            QuestionOption("b", "Amazon S3", isCorrect = false),
        ),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )
    private val originalDigest = QuestionDigest.of(original)

    private fun assessment(verdict: Verdict) = Assessment(
        dimension = ReviewDimension.FACTUAL_CORRECTNESS,
        verdict = verdict,
        explanation = "x",
        evidenceBasis = EvidenceBasis.SUPPLIED_GUIDELINES,
        confidence = 0.9,
    )

    private val failingReport = ReviewReport(listOf(assessment(Verdict.FAIL)))
    private val passingReport = ReviewReport(listOf(assessment(Verdict.PASS)))

    /** The original (by stem) reviews as FAIL, the proposal as PASS. */
    private val reviews = mockk<ReviewQuestionUseCase>().also { useCase ->
        coEvery { useCase.execute(any()) } answers {
            val stem = firstArg<QuestionUnderReview>().stem
            ReviewOutcome.Reviewed(if (stem == original.stem) failingReport else passingReport)
        }
    }

    private class FakeChunks(private val store: Map<Pair<String, String>, ReferenceChunk>) : ReferenceChunkPort {
        override suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>) = Unit
        override suspend fun chunk(inspectionId: InspectionId, chunkId: ChunkId): ReferenceChunk? =
            store[inspectionId.value to chunkId.value]
    }

    /** The stored original, as `DynamoOriginalQuestionStore` returns it. */
    private class FakeOriginals(private val stored: Map<String, QuestionUnderReview>) : OriginalQuestionPort {
        override suspend fun original(inspectionId: InspectionId): QuestionUnderReview? = stored[inspectionId.value]
    }

    private val originals = FakeOriginals(mapOf(inspectionId to original))

    private val chunks = FakeChunks(
        mapOf((inspectionId to "chunk-s3") to ReferenceChunk(ChunkId("chunk-s3"), "CHUNK-TEXT-SENTINEL", "guide")),
    )

    // ---- the real tool outputs ---------------------------------------------------------------

    private fun questionMap(stem: String, correct: String, withExplanations: Boolean) = mapOf(
        "stem" to stem,
        "format" to "MULTIPLE_CHOICE",
        "options" to listOf("a" to "Amazon EC2", "b" to "Amazon S3").map { (id, text) ->
            buildMap<String, Any?> {
                put("id", id)
                put("text", text)
                put("isCorrect", id == correct)
                if (withExplanations) put("explanation", "why $id")
            }
        },
    )

    /** The review and validate tools take only the inspection id (F-006, F-007): the question is loaded from the store. */
    private val originalEvent: Map<String, Any?> = mapOf("inspectionId" to inspectionId)
    private val proposalStem = "Which AWS service provides object storage in the cloud?"
    private val revalidateEvent: Map<String, Any?> = mapOf(
        "question" to questionMap(proposalStem, correct = "b", withExplanations = true),
        "changes" to listOf(mapOf("target" to "option:b", "what" to "marked S3 correct", "why" to "S3 is object storage")),
        "citations" to listOf(mapOf("chunkId" to "chunk-s3", "supports" to "S3 is object storage")),
    )

    private fun fetchEvent(chunkId: String) = mapOf("inspectionId" to inspectionId, "chunkId" to chunkId)

    private fun validate(event: Map<String, Any?>) = ValidateQuestionStructureHandler(originals).handle(event)
    private fun review(event: Map<String, Any?>) = ReviewQuestionHandler(reviews, originals).handle(event)
    private fun fetch(event: Map<String, Any?>) = FetchReferenceChunkHandler(chunks).handle(event)
    private fun revalidate(event: Map<String, Any?>) = RevalidateCorrectedQuestionHandler(reviews).handle(event)

    // ---- how a result reaches the reducer ----------------------------------------------------

    private enum class Delivery { TEXT, JSON, MCP_WRAPPED_TEXT }

    private fun toJson(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k as String to toJson(v) })
        is List<*> -> JsonArray(value.map(::toJson))
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        else -> JsonPrimitive(value.toString())
    }

    private fun toDocument(value: Any?): Document? = when (value) {
        null -> null
        is Map<*, *> -> Document.Map(value.entries.associate { (k, v) -> k as String to toDocument(v) })
        is List<*> -> Document.List(value.map(::toDocument))
        is Boolean -> Document.Boolean(value)
        is Number -> Document.Number(value)
        else -> Document.String(value.toString())
    }

    private fun resultDelta(index: Int, output: Map<String, Any?>, delivery: Delivery): InvokeHarnessStreamOutput {
        val piece = when (delivery) {
            Delivery.TEXT -> HarnessToolResultBlockDelta.Text(toJson(output).toString())
            Delivery.JSON -> HarnessToolResultBlockDelta.Json(toDocument(output)!!)
            Delivery.MCP_WRAPPED_TEXT -> HarnessToolResultBlockDelta.Text(
                buildJsonObject {
                    put(
                        "content",
                        JsonArray(listOf(buildJsonObject { put("type", "text"); put("text", toJson(output).toString()) })),
                    )
                }.toString(),
            )
        }
        return delta(index, HarnessContentBlockDelta.ToolResult(listOf(piece)))
    }

    private fun start(index: Int, start: HarnessContentBlockStart): InvokeHarnessStreamOutput =
        InvokeHarnessStreamOutput.ContentBlockStart(
            HarnessContentBlockStartEvent { contentBlockIndex = index; this.start = start },
        )

    private fun delta(index: Int, delta: HarnessContentBlockDelta): InvokeHarnessStreamOutput =
        InvokeHarnessStreamOutput.ContentBlockDelta(
            HarnessContentBlockDeltaEvent { contentBlockIndex = index; this.delta = delta },
        )

    /** One complete call as the stream carries it: toolUse start, input, toolResult start, result body. */
    private fun HarnessStreamReducer.call(
        n: Int,
        tool: String,
        input: Map<String, Any?>,
        output: Map<String, Any?>,
        delivery: Delivery,
    ) {
        val id = "u$n"
        accept(start(n * 2, HarnessContentBlockStart.ToolUse(HarnessToolUseBlockStart { toolUseId = id; name = "target___$tool" })))
        accept(delta(n * 2, HarnessContentBlockDelta.ToolUse(HarnessToolUseBlockDelta { this.input = toJson(input).toString() })))
        accept(
            start(
                n * 2 + 1,
                HarnessContentBlockStart.ToolResult(
                    HarnessToolResultBlockStart { toolUseId = id; status = HarnessToolUseStatus.fromValue("success") },
                ),
            ),
        )
        accept(resultDelta(n * 2 + 1, output, delivery))
    }

    private fun observe(
        tool: String,
        input: Map<String, Any?>,
        output: Map<String, Any?>,
        delivery: Delivery,
    ) = HarnessStreamReducer().also { it.call(0, tool, input, output, delivery) }.observedRun().calls.single()

    // ---- 1. wire contract: success and failure of all four tools, three deliveries -------------

    @Test
    fun `validate_question_structure success and failure cross the wire`() {
        Delivery.entries.forEach { delivery ->
            val ok = observe("validate_question_structure", originalEvent, validate(originalEvent), delivery)
            assertEquals(ToolResult.Succeeded(ToolName.VALIDATE_QUESTION_STRUCTURE, ToolPayload.Opaque), ok.result, "$delivery")
            assertEquals(ObservedToolBody.Structure(originalDigest, StructuralOutcome.Valid), ok.body, "$delivery")

            val bad = observe("validate_question_structure", emptyMap(), validate(emptyMap()), delivery)
            assertEquals(ToolResult.Failed(ToolName.VALIDATE_QUESTION_STRUCTURE, FailureReason.INVALID_ARGUMENTS), bad.result, "$delivery")
            assertNull(bad.body, "$delivery")
        }
    }

    @Test
    fun `review_question success carries the originals digest and failure maps its reason`() {
        Delivery.entries.forEach { delivery ->
            val ok = observe("review_question", originalEvent, review(originalEvent), delivery)
            assertIs<ToolResult.Succeeded>(ok.result, "$delivery")
            val body = assertIs<ObservedToolBody.Review>(ok.body, "$delivery")
            assertEquals(originalDigest, body.digest, "$delivery")
            assertEquals(ReviewOutcome.Reviewed(failingReport), body.outcome, "$delivery")

            val bad = observe("review_question", emptyMap(), review(emptyMap()), delivery)
            assertEquals(ToolResult.Failed(ToolName.REVIEW_QUESTION, FailureReason.INVALID_ARGUMENTS), bad.result, "$delivery")
            assertNull(bad.body, "$delivery")
        }
    }

    @Test
    fun `a tool exception is a FAILED INTERNAL envelope and is observed as a failure`() {
        val throwing = mockk<ReviewQuestionUseCase>()
        coEvery { throwing.execute(any()) } throws IllegalStateException("boom")
        val output = ReviewQuestionHandler(throwing, originals).handle(originalEvent)
        assertEquals("FAILED", output["status"])
        Delivery.entries.forEach { delivery ->
            val call = observe("review_question", originalEvent, output, delivery)
            assertEquals(ToolResult.Failed(ToolName.REVIEW_QUESTION, FailureReason.INTERNAL), call.result, "$delivery")
            assertNull(call.body, "$delivery")
        }
    }

    @Test
    fun `fetch_reference_chunk success observes the requested id and failure maps NOT_FOUND`() {
        Delivery.entries.forEach { delivery ->
            val input = fetchEvent("chunk-s3")
            val ok = observe("fetch_reference_chunk", input, fetch(input), delivery)
            assertEquals(
                ToolResult.Succeeded(ToolName.FETCH_REFERENCE_CHUNK, ToolPayload.ReferenceChunkFetched(ChunkId("chunk-s3"))),
                ok.result,
                "$delivery",
            )
            assertEquals(ObservedToolBody.Chunk(ChunkId("chunk-s3")), ok.body, "$delivery")

            val missing = fetchEvent("chunk-other")
            val gone = observe("fetch_reference_chunk", missing, fetch(missing), delivery)
            assertEquals(ToolResult.Failed(ToolName.FETCH_REFERENCE_CHUNK, FailureReason.NOT_FOUND), gone.result, "$delivery")
            assertNull(gone.body, "$delivery")

            val invalid = fetchEvent("bad id!")
            val rejected = observe("fetch_reference_chunk", invalid, fetch(invalid), delivery)
            assertEquals(ToolResult.Failed(ToolName.FETCH_REFERENCE_CHUNK, FailureReason.INVALID_ARGUMENTS), rejected.result, "$delivery")
        }
    }

    @Test
    fun `revalidate_corrected_question success carries its result and failure maps its reason`() {
        Delivery.entries.forEach { delivery ->
            val ok = observe("revalidate_corrected_question", revalidateEvent, revalidate(revalidateEvent), delivery)
            assertIs<ToolResult.Succeeded>(ok.result, "$delivery")
            val body = assertIs<ObservedToolBody.Revalidation>(ok.body, "$delivery")
            assertEquals(proposalStem, body.proposal.stem, "$delivery")
            assertEquals(StructuralOutcome.Valid, body.revalidation.structural, "$delivery")
            assertEquals(passingReport, body.revalidation.review, "$delivery")
            assertTrue(body.revalidation.complete, "$delivery")

            val bad = observe("revalidate_corrected_question", emptyMap(), revalidate(emptyMap()), delivery)
            assertEquals(
                ToolResult.Failed(ToolName.REVALIDATE_CORRECTED_QUESTION, FailureReason.INVALID_ARGUMENTS),
                bad.result,
                "$delivery",
            )
            assertNull(bad.body, "$delivery")
        }
    }

    @Test
    fun `an unreadable envelope is never a success`() {
        val malformed = listOf(
            mapOf("data" to mapOf("chunkId" to "chunk-s3")),
            mapOf("status" to "OK", "data" to mapOf("chunkId" to "chunk-s3")),
            mapOf("status" to "SUCCEEDED"),
            mapOf("status" to "SUCCEEDED", "data" to "not an object"),
            mapOf("status" to "SUCCEEDED", "data" to mapOf("chunkId" to "chunk-s3").let { mapOf("unrelated" to it) }),
            mapOf("status" to "FAILED", "reason" to "NOT_A_REASON"),
            mapOf("chunkId" to "chunk-s3", "text" to chunkText),
        )
        malformed.forEach { output ->
            Delivery.entries.forEach { delivery ->
                val call = observe("fetch_reference_chunk", fetchEvent("chunk-s3"), output, delivery)
                assertIs<ToolResult.Failed>(call.result, "$output $delivery")
                assertNull(call.body, "$output $delivery")
            }
        }
    }

    // ---- 2. end to end: observed run -> report -------------------------------------------------

    /** SCN-001-like run: validate, review of the original, fetch of chunk-s3 (real or failing), revalidate. */
    private fun scn001Run(fetchedChunk: String, delivery: Delivery): HarnessStreamReducer {
        val reducer = HarnessStreamReducer()
        reducer.call(0, "validate_question_structure", originalEvent, validate(originalEvent), delivery)
        reducer.call(1, "review_question", originalEvent, review(originalEvent), delivery)
        val fetchInput = fetchEvent(fetchedChunk)
        reducer.call(2, "fetch_reference_chunk", fetchInput, fetch(fetchInput), delivery)
        reducer.call(3, "revalidate_corrected_question", revalidateEvent, revalidate(revalidateEvent), delivery)
        return reducer
    }

    /** The same assembly path as `InspectionRunner.complete`: the observed run and the last admitted arguments. */
    private fun assemble(reducer: HarnessStreamReducer) = reducer.revalidateArguments().last().let { args ->
        ReportAssembler.assemble(
            ReportAssembler.Input(
                original = original,
                run = reducer.observedRun(),
                maxAttempts = 2,
                proposalId = ProposalId("proposal-1"),
                agentChanges = args.changes,
                agentCitations = args.citations,
                agentFindings = args.agentFindings,
                proposedExamContext = args.proposedExamContext,
            ),
        )
    }

    @Test
    fun `an SCN-001 run with every tool succeeding is REPAIRED with its citation kept`() {
        Delivery.entries.forEach { delivery ->
            val report = assemble(scn001Run("chunk-s3", delivery))
            assertEquals(RepairVerdict.REPAIRED, report.verdict, "$delivery")
            assertEquals(listOf(EvidenceCitation(ChunkId("chunk-s3"), "S3 is object storage")), report.proposal?.citations, "$delivery")
            assertEquals(original, report.original, "$delivery")
            assertTrue(report.unresolvedFindings.isEmpty(), "$delivery ${report.unresolvedFindings}")
        }
    }

    @Test
    fun `the same run with the fetch FAILED is UNRESOLVED, never REPAIRED, and the citation is stripped`() {
        Delivery.entries.forEach { delivery ->
            // "chunk-missing" is a well-formed id the inspection does not hold: the tool answers FAILED/NOT_FOUND
            // inside a successful MCP response, which is exactly what used to be recorded as a success.
            val reducer = scn001Run("chunk-missing", delivery)
            val calls = reducer.observedRun().calls
            assertEquals(ToolResult.Failed(ToolName.FETCH_REFERENCE_CHUNK, FailureReason.NOT_FOUND), calls[2].result, "$delivery")
            assertTrue(reducer.observedRun().fetchedChunkIds.isEmpty(), "$delivery")

            val report = assemble(reducer)
            // Rule 1 of FinalVerdictPolicy: any Failed tool result makes the run UNRESOLVED. The success run
            // above is REPAIRED, so a failed fetch is strictly worse and can never be REPAIRED.
            assertEquals(RepairVerdict.UNRESOLVED, report.verdict, "$delivery")
            assertTrue(report.proposal?.citations.orEmpty().isEmpty(), "$delivery")
            assertTrue(
                report.unresolvedFindings.any { it.reason == "unsupported citation" },
                "$delivery ${report.unresolvedFindings}",
            )
        }
    }

    @Test
    fun `content of a fetched chunk never enters the observed run`() {
        val run = scn001Run("chunk-s3", Delivery.TEXT).observedRun()
        assertTrue(run.calls.none { it.toString().contains(chunkText) })
    }
}
