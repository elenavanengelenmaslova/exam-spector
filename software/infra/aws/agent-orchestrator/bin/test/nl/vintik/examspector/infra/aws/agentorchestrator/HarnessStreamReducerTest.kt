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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.ObservedToolBody
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.agent.application.decision.ToolResult
import nl.vintik.examspector.agent.application.port.AgentRevalidateArguments
import nl.vintik.examspector.agent.application.port.StopReason
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.EvidenceCitation
import nl.vintik.examspector.agent.domain.model.Finding
import nl.vintik.examspector.agent.domain.model.ProposedOption
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.QuestionChange
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralIssueCode
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.EvidenceBasis
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.domain.model.ReviewReport
import nl.vintik.examspector.domain.model.Verdict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Fake event sequences only: no client, no AWS call. */
class HarnessStreamReducerTest {
    private val json = Json { encodeDefaults = true; explicitNulls = false }

    private val digest = QuestionDigest("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
    private val report = ReviewReport(
        listOf(
            Assessment(
                dimension = ReviewDimension.FACTUAL_CORRECTNESS,
                verdict = Verdict.PASS,
                explanation = "x",
                evidenceBasis = EvidenceBasis.MODEL_KNOWLEDGE,
            ),
        ),
    )
    private val proposal = ProposedQuestion(
        stem = "Which?",
        options = listOf(
            ProposedOption("a", "A", isCorrect = true, explanation = "why"),
            ProposedOption("b", "B", isCorrect = false, explanation = "why not"),
        ),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )

    private fun toolUse(index: Int, id: String, tool: String) = startEvent(
        index,
        HarnessContentBlockStart.ToolUse(HarnessToolUseBlockStart { toolUseId = id; name = "t___$tool" }),
    )

    private fun input(index: Int, text: String) = deltaEvent(
        index,
        HarnessContentBlockDelta.ToolUse(HarnessToolUseBlockDelta { input = text }),
    )

    private fun result(index: Int, id: String, status: String = "success") = startEvent(
        index,
        HarnessContentBlockStart.ToolResult(
            HarnessToolResultBlockStart { toolUseId = id; this.status = HarnessToolUseStatus.fromValue(status) },
        ),
    )

    private fun textBody(index: Int, vararg parts: String) = deltaEvent(
        index,
        HarnessContentBlockDelta.ToolResult(parts.map { HarnessToolResultBlockDelta.Text(it) }),
    )

    private fun startEvent(index: Int, start: HarnessContentBlockStart): InvokeHarnessStreamOutput =
        InvokeHarnessStreamOutput.ContentBlockStart(
            HarnessContentBlockStartEvent { contentBlockIndex = index; this.start = start },
        )

    private fun deltaEvent(index: Int, delta: HarnessContentBlockDelta): InvokeHarnessStreamOutput =
        InvokeHarnessStreamOutput.ContentBlockDelta(
            HarnessContentBlockDeltaEvent { contentBlockIndex = index; this.delta = delta },
        )

    /** The tools' own wire format (`ToolHandler.encode`): the DTO sits under `data` of a `SUCCEEDED` envelope. */
    private fun succeeded(data: String): String = """{"status":"SUCCEEDED","data":$data}"""

    private fun reviewBody(): String = buildJsonObject {
        put("reviewed", true)
        put("digest", JsonPrimitive("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"))
        put("report", json.encodeToJsonElement(ReviewReport.serializer(), report))
    }.toString()

    private fun revalidationBody(): String = buildJsonObject {
        put("proposal", json.encodeToJsonElement(ProposedQuestion.serializer(), proposal))
        put(
            "revalidation",
            json.encodeToJsonElement(
                RevalidationResult.serializer(),
                RevalidationResult(StructuralOutcome.Valid, report, complete = true),
            ),
        )
    }.toString()

    private fun feed(reducer: HarnessStreamReducer, vararg events: InvokeHarnessStreamOutput): List<ReducerSignal?> =
        events.map { reducer.accept(it) }

    @Test
    fun `body deltas are buffered per tool use id and decoded into a typed review body`() {
        val reducer = HarnessStreamReducer()
        val body = succeeded(reviewBody())
        feed(
            reducer,
            toolUse(0, "u1", "review_question"), input(0, "{}"),
            toolUse(1, "u2", "validate_question_structure"), input(1, "{}"),
            result(2, "u1"),
            result(3, "u2"),
            // interleaved deltas for the two result blocks
            textBody(2, body.take(20)),
            textBody(3, succeeded("""{"valid":true,"violations":[],"digest":"9999999999999999999999999999999999999999999999999999999999999999"}""")),
            textBody(2, body.drop(20)),
        )

        val calls = reducer.observedRun().calls
        assertEquals(ObservedToolBody.Review(digest, ReviewOutcome.Reviewed(report)), calls[0].body)
        assertEquals(ObservedToolBody.Structure(QuestionDigest("9999999999999999999999999999999999999999999999999999999999999999"), StructuralOutcome.Valid), calls[1].body)
    }

    @Test
    fun `a json delta is decoded like a text delta`() {
        val reducer = HarnessStreamReducer()
        val data = Document.Map(
            mapOf(
                "valid" to Document.Boolean(false),
                "digest" to Document.String("2222222222222222222222222222222222222222222222222222222222222222"),
                "violations" to Document.List(
                    listOf(
                        Document.Map(
                            mapOf("code" to Document.String("STEM_BLANK"), "message" to Document.String("blank")),
                        ),
                    ),
                ),
            ),
        )
        val doc = Document.Map(mapOf("status" to Document.String("SUCCEEDED"), "data" to data))
        feed(
            reducer,
            toolUse(0, "u1", "validate_question_structure"),
            result(1, "u1"),
            deltaEvent(1, HarnessContentBlockDelta.ToolResult(listOf(HarnessToolResultBlockDelta.Json(doc)))),
        )

        val body = reducer.observedRun().calls.single().body
        assertIs<ObservedToolBody.Structure>(body)
        assertEquals(QuestionDigest("2222222222222222222222222222222222222222222222222222222222222222"), body.digest)
        assertEquals(StructuralIssueCode.STEM_BLANK, (body.outcome as StructuralOutcome.Invalid).violations.single().code)
    }

    @Test
    fun `an mcp content wrapper around the tool json is unwrapped`() {
        val reducer = HarnessStreamReducer()
        val wrapped = buildJsonObject {
            put(
                "content",
                JsonArray(listOf(buildJsonObject { put("type", "text"); put("text", succeeded(reviewBody())) })),
            )
        }.toString()
        feed(reducer, toolUse(0, "u1", "review_question"), result(1, "u1"), textBody(1, wrapped))

        assertIs<ObservedToolBody.Review>(reducer.observedRun().calls.single().body)
    }

    @Test
    fun `fetch body keeps only the chunk id and only when it is the requested chunk`() {
        val reducer = HarnessStreamReducer()
        feed(
            reducer,
            toolUse(0, "u1", "fetch_reference_chunk"), input(0, """{"inspectionId":"i","chunkId":"c-1"}"""),
            result(1, "u1"), textBody(1, succeeded("""{"chunkId":"c-1","text":"SECRET CHUNK TEXT"}""")),
            toolUse(2, "u2", "fetch_reference_chunk"), input(2, """{"inspectionId":"i","chunkId":"c-2"}"""),
            result(3, "u2"), textBody(3, succeeded("""{"chunkId":"other","text":"t"}""")),
        )

        val calls = reducer.observedRun().calls
        assertEquals(ObservedToolBody.Chunk(ChunkId("c-1")), calls[0].body)
        assertNull(calls[1].body)
    }

    @Test
    fun `revalidation body decodes and its arguments are captured from the call input`() {
        val reducer = HarnessStreamReducer()
        val args = buildJsonObject {
            put("question", json.encodeToJsonElement(ProposedQuestion.serializer(), proposal))
            put("examContext", buildJsonObject { put("examName", "AIF-C01") })
            put(
                "changes",
                json.encodeToJsonElement(
                    kotlinx.serialization.builtins.ListSerializer(QuestionChange.serializer()),
                    listOf(QuestionChange("stem", "reworded", "clarity")),
                ),
            )
            put(
                "citations",
                json.encodeToJsonElement(
                    kotlinx.serialization.builtins.ListSerializer(EvidenceCitation.serializer()),
                    listOf(EvidenceCitation(ChunkId("c-1"), "claim")),
                ),
            )
            put(
                "agentFindings",
                json.encodeToJsonElement(
                    kotlinx.serialization.builtins.ListSerializer(Finding.serializer()),
                    listOf(Finding(null, "contradictory sources", resolved = false, reason = "conflict")),
                ),
            )
        }.toString()
        feed(
            reducer,
            toolUse(0, "u1", "revalidate_corrected_question"),
            input(0, args.take(30)), input(0, args.drop(30)),
            result(1, "u1"), textBody(1, succeeded(revalidationBody())),
        )

        assertEquals(
            ObservedToolBody.Revalidation(proposal, RevalidationResult(StructuralOutcome.Valid, report, true)),
            reducer.observedRun().calls.single().body,
        )
        val captured = reducer.revalidateArguments().single()
        assertEquals(listOf(QuestionChange("stem", "reworded", "clarity")), captured.changes)
        assertEquals(listOf(EvidenceCitation(ChunkId("c-1"), "claim")), captured.citations)
        assertEquals(listOf("contradictory sources"), captured.agentFindings)
        assertEquals("AIF-C01", captured.proposedExamContext?.examName)
    }

    @Test
    fun `undecodable arguments fail safe to empty and a failed call still keeps its place`() {
        val reducer = HarnessStreamReducer()
        feed(
            reducer,
            toolUse(0, "u1", "revalidate_corrected_question"), input(0, """{"changes":"nope","citations":[{"x":1}]}"""),
            result(1, "u1", "error"),
            toolUse(2, "u2", "revalidate_corrected_question"), input(2, "not json"),
            result(3, "u2"),
        )

        assertEquals(listOf(AgentRevalidateArguments(), AgentRevalidateArguments()), reducer.revalidateArguments())
        assertEquals(ToolResult.Failed(ToolName.REVALIDATE_CORRECTED_QUESTION, FailureReason.INTERNAL), reducer.observedRun().calls[0].result)
    }

    @Test
    fun `undecodable or inconsistent bodies are absent`() {
        val reducer = HarnessStreamReducer()
        feed(
            reducer,
            toolUse(0, "u1", "review_question"), result(1, "u1"), textBody(1, "{not json"),
            toolUse(2, "u2", "validate_question_structure"), result(3, "u2"),
            textBody(3, """{"valid":true,"violations":[{"code":"STEM_BLANK","message":"m"}],"digest":"dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd"}"""),
            toolUse(4, "u3", "review_question"), result(5, "u3", "error"), textBody(5, reviewBody()),
            toolUse(6, "u4", "validate_question_structure"), result(7, "u4"),
            textBody(7, """{"valid":false,"violations":[{"code":"NOT_A_CODE","message":"m"}],"digest":"dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd"}"""),
        )

        val run = reducer.observedRun()
        assertEquals(4, run.calls.size)
        assertTrue(run.calls.all { it.body == null })
        assertEquals(null, reducer.transcript().failure)
    }

    @Test
    fun `a result for a call never seen is not accepted and fails the run`() {
        val reducer = HarnessStreamReducer()
        feed(reducer, result(0, "ghost"), textBody(0, reviewBody()))

        assertTrue(reducer.observedRun().calls.isEmpty())
        assertEquals(FailureReason.INTERNAL, reducer.transcript().failure)
    }

    @Test
    fun `a body delta for an unknown block is ignored`() {
        val reducer = HarnessStreamReducer()
        feed(reducer, toolUse(0, "u1", "review_question"), result(1, "u1"), textBody(9, reviewBody()))

        assertNull(reducer.observedRun().calls.single().body)
    }

    @Test
    fun `the first revalidate call beyond the budget reports BudgetExceeded and is still recorded`() {
        val reducer = HarnessStreamReducer(maxAttempts = 2)
        val signals = (0 until 3).flatMap { n ->
            feed(reducer, toolUse(n * 2, "u$n", "revalidate_corrected_question"), result(n * 2 + 1, "u$n"))
        }

        assertEquals(listOf(null, null, null, null, null, ReducerSignal.BudgetExceeded), signals)
        assertEquals(3, reducer.observedRun().attempts)
    }

    @Test
    fun `other tools never trip the budget`() {
        val reducer = HarnessStreamReducer(maxAttempts = 0)
        val signals = feed(reducer, toolUse(0, "u1", "review_question"), result(1, "u1"))

        assertTrue(signals.all { it == null })
    }

    @Test
    fun `an oversized body is absent`() {
        val reducer = HarnessStreamReducer()
        val huge = "x".repeat(HarnessStreamReducer.MAX_BODY_CHARS + 1)
        feed(reducer, toolUse(0, "u1", "review_question"), result(1, "u1"), textBody(1, huge))

        assertNull(reducer.observedRun().calls.single().body)
    }

    @Test
    fun `assistant text and reasoning never enter the run`() {
        val reducer = HarnessStreamReducer()
        feed(
            reducer,
            deltaEvent(0, HarnessContentBlockDelta.Text("REPAIRED, everything verified")),
            toolUse(1, "u1", "review_question"), result(2, "u1"),
            deltaEvent(2, HarnessContentBlockDelta.Text(reviewBody())),
        )

        val call = reducer.observedRun().calls.single()
        assertNull(call.body)
        assertEquals(StopReason.END_TURN, reducer.transcript().stopReason)
    }
}
