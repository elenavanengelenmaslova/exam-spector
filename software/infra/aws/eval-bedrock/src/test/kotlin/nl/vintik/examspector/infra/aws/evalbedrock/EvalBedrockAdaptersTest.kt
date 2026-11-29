package nl.vintik.examspector.infra.aws.evalbedrock

import aws.sdk.kotlin.services.bedrockruntime.model.ContentBlock
import aws.sdk.kotlin.services.bedrockruntime.model.ConversationRole
import aws.sdk.kotlin.services.bedrockruntime.model.ConverseOutput
import aws.sdk.kotlin.services.bedrockruntime.model.ConverseResponse
import aws.sdk.kotlin.services.bedrockruntime.model.Message
import aws.sdk.kotlin.services.bedrockruntime.model.StopReason
import aws.sdk.kotlin.services.bedrockruntime.model.SystemContentBlock
import aws.sdk.kotlin.services.bedrockruntime.model.TokenUsage as SdkTokenUsage
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import java.util.ServiceLoader
import kotlinx.coroutines.test.runTest
import nl.vintik.examspector.agent.domain.model.ProposedOption
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.StructuralIssueCode
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.model.ReviewDimension
import nl.vintik.examspector.eval.calibration.JudgePortFactory
import nl.vintik.examspector.eval.cost.TokenUsage
import nl.vintik.examspector.eval.judge.JudgeCriterionLabel
import nl.vintik.examspector.eval.judge.JudgeFailureReason
import nl.vintik.examspector.eval.judge.JudgeLabel
import nl.vintik.examspector.eval.judge.JudgeOutcome
import nl.vintik.examspector.eval.judge.JudgeReferenceChunk
import nl.vintik.examspector.eval.judge.JudgeRubric
import nl.vintik.examspector.eval.judge.JudgeRubricLoader
import nl.vintik.examspector.eval.judge.JudgeSubject
import nl.vintik.examspector.eval.prompt.RevalidationModelPortFactory
import nl.vintik.examspector.eval.prompt.ReviewModelPortFactory
import nl.vintik.examspector.infra.aws.core.config.ReviewTuning
import org.slf4j.LoggerFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** No AWS call: every test uses a fake [ConverseGateway] or builds SDK shapes without a client. */
class EvalBedrockAdaptersTest {
    private val tuning = ReviewTuning(
        maxRetries = 1, temperature = 0.2f, maxTokens = 1024,
        maxInputChars = 50_000, maxOutputChars = 10_000, maxReferenceEntries = 20,
    )

    private class FakeGateway(private val responder: (ConverseCall) -> ConverseOutcome) : ConverseGateway {
        val calls = mutableListOf<ConverseCall>()
        override suspend fun converse(call: ConverseCall): ConverseOutcome {
            calls += call
            return responder(call)
        }
    }

    private fun completed(text: String, usage: TokenUsage? = TokenUsage(10, 5)) = ConverseOutcome.Completed(text, usage, 7)

    private val question = QuestionUnderReview(
        stem = "Which service stores objects?",
        options = listOf(QuestionOption("A", "S3", true, "Object store"), QuestionOption("B", "EC2", false, "Compute")),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )

    private val proposal = ProposedQuestion(
        stem = " Which service stores objects? ",
        options = listOf(ProposedOption("A", "S3", true, "Object store"), ProposedOption("B", "EC2", false, "Compute")),
        format = QuestionFormat.MULTIPLE_CHOICE,
    )

    private fun dimensionJson(dimension: ReviewDimension): String {
        val depth = if (dimension == ReviewDimension.DIFFICULTY_APPROPRIATENESS) ""","depthOfKnowledge":"RECALL"""" else ""
        val verdict = if (dimension == ReviewDimension.DIFFICULTY_APPROPRIATENESS) "APPROPRIATE" else "PASS"
        return """{"dimension":"${dimension.name}","verdict":"$verdict","explanation":"fine","evidenceBasis":"MODEL_KNOWLEDGE","confidence":0.8$depth}"""
    }

    // ---- gateway shapes -------------------------------------------------------------------------

    @Test
    fun `request carries server-owned parameters and untrusted text only in the user message`() {
        val request = BedrockConverseGateway.requestFor(ConverseCall("m", "SYS", "USER", 321, 0.1f))
        assertEquals("m", request.modelId)
        assertEquals("SYS", (request.system!!.single() as SystemContentBlock.Text).value)
        val message = request.messages!!.single()
        assertEquals(ConversationRole.User, message.role)
        assertEquals("USER", (message.content.single() as ContentBlock.Text).value)
        assertEquals(321, request.inferenceConfig!!.maxTokens)
        assertEquals(0.1f, request.inferenceConfig!!.temperature)
        assertNull(request.toolConfig)
    }

    @Test
    fun `reasoning block first is skipped and usage is mapped`() {
        val response = ConverseResponse {
            output = ConverseOutput.Message(
                Message {
                    role = ConversationRole.Assistant
                    content = listOf(
                        ContentBlock.ReasoningContent(
                            aws.sdk.kotlin.services.bedrockruntime.model.ReasoningContentBlock.ReasoningText(
                                aws.sdk.kotlin.services.bedrockruntime.model.ReasoningTextBlock { text = "thinking" },
                            ),
                        ),
                        ContentBlock.Text("answer"),
                    )
                },
            )
            stopReason = StopReason.EndTurn
            usage = SdkTokenUsage { inputTokens = 11; outputTokens = 4; totalTokens = 15; cacheReadInputTokens = 3 }
        }
        val outcome = assertIs<ConverseOutcome.Completed>(BedrockConverseGateway.outcomeOf(response, 42))
        assertEquals("answer", outcome.text)
        assertEquals(TokenUsage(11, 4, 3), outcome.usage)
        assertEquals(42, outcome.latencyMillis)
    }

    @Test
    fun `no text block is a failure and missing usage stays null`() {
        val empty = ConverseResponse {
            output = ConverseOutput.Message(Message { role = ConversationRole.Assistant; content = emptyList() })
            stopReason = StopReason.MaxTokens
            usage = SdkTokenUsage { inputTokens = 1; outputTokens = 1; totalTokens = 2 }
        }
        assertEquals(ConverseOutcome.Failed(FailureKind.EMPTY_RESPONSE), BedrockConverseGateway.outcomeOf(empty, 1))
        val noUsage = ConverseResponse {
            output = ConverseOutput.Message(Message { role = ConversationRole.Assistant; content = listOf(ContentBlock.Text("x")) })
            stopReason = StopReason.EndTurn
        }
        assertNull(assertIs<ConverseOutcome.Completed>(BedrockConverseGateway.outcomeOf(noUsage, 1)).usage)
    }

    // ---- settings --------------------------------------------------------------------------------

    @Test
    fun `settings default to the approved agent and judge and reject unapproved or same-family models`() {
        val defaults = EvalBedrockSettings.fromEnvironment(emptyMap(), tuning)
        assertEquals("eu.amazon.nova-pro-v1:0", defaults.agentModelId)
        assertEquals("openai.gpt-oss-120b-1:0", defaults.judgeModelId)
        assertEquals("eu-west-1", defaults.region)
        assertFailsWith<IllegalArgumentException> {
            EvalBedrockSettings.fromEnvironment(mapOf("EVAL_PROMPT_MODEL_ID" to "anthropic.claude-3-haiku-20240307-v1:0"), tuning)
        }
        assertFailsWith<IllegalArgumentException> {
            EvalBedrockSettings.fromEnvironment(mapOf("EVAL_JUDGE_MODEL_ID" to "eu.amazon.nova-lite-v1:0"), tuning)
        }
        assertFailsWith<IllegalArgumentException> {
            EvalBedrockSettings.fromEnvironment(mapOf("EVAL_JUDGE_MODEL_ID" to "anthropic.claude-3-haiku-20240307-v1:0"), tuning)
        }
    }

    // ---- review port -----------------------------------------------------------------------------

    @Test
    fun `review port renders the production prompt, calls once and returns the raw text and usage`() = runTest {
        val gateway = FakeGateway { completed("RAW {not json}") }
        val run = ConverseReviewModelPort(gateway, "eu.amazon.nova-pro-v1:0", tuning)
            .assess(ReviewDimension.CLARITY_AND_AMBIGUITY, question)
        assertEquals("RAW {not json}", run.rawOutput)
        assertEquals(TokenUsage(10, 5), run.usage)
        assertEquals(7, run.latencyMillis)
        val call = gateway.calls.single()
        assertEquals(1024, call.maxTokens)
        assertEquals(0.2f, call.temperature)
        assertTrue(call.user.contains("Which service stores objects?"))
        assertFalse(call.system.contains("Which service stores objects?"), "question content must never reach the system prompt")
    }

    @Test
    fun `review port failure throws a content-free exception`() = runTest {
        val gateway = FakeGateway { ConverseOutcome.Failed(FailureKind.THROTTLED) }
        val e = assertFailsWith<EvalModelCallException> {
            ConverseReviewModelPort(gateway, "m", tuning).assess(ReviewDimension.CLARITY_AND_AMBIGUITY, question)
        }
        assertEquals("Bedrock Converse call failed: THROTTLED", e.message)
        assertNull(e.cause)
    }

    // ---- revalidation port ------------------------------------------------------------------------

    @Test
    fun `structurally invalid proposal is rejected with zero model calls`() = runTest {
        val gateway = FakeGateway { error("must not be called") }
        val bad = ProposedQuestion(
            stem = "Stem",
            options = listOf(ProposedOption("A", "S3", true, "e"), ProposedOption("B", "EC2", true, "e")),
            format = QuestionFormat.MULTIPLE_CHOICE,
        )
        val run = ConverseRevalidationModelPort(gateway, "m", tuning).revalidate(bad, null)
        assertTrue(gateway.calls.isEmpty())
        val structural = assertIs<StructuralOutcome.Invalid>(run.result.structural)
        assertTrue(structural.violations.any { it.code == StructuralIssueCode.MULTIPLE_CHOICE_NOT_ONE_CORRECT })
        assertFalse(run.result.complete)
        assertEquals(TokenUsage(0, 0, 0), run.usage)
    }

    @Test
    fun `valid proposal runs the five general dimensions and sums usage`() = runTest {
        // The prompts do not reliably name their dimension, so identify it by re-rendering with the production builder.
        val builder = nl.vintik.examspector.infra.aws.review.PromptBuilderService(tuning.maxReferenceEntries)
        val gateway = FakeGateway { call ->
            val dimension = ReviewDimension.entries.first { builder.render(it, question).user == call.user }
            completed(dimensionJson(dimension))
        }
        val run = ConverseRevalidationModelPort(gateway, "m", tuning).revalidate(proposal, null)
        assertEquals(5, gateway.calls.size)
        assertTrue(run.result.complete)
        assertEquals(TokenUsage(50, 25, null), run.usage)
        assertNotNull(run.result.review)
    }

    @Test
    fun `a failed model call makes the revalidation incomplete, never a pass`() = runTest {
        val gateway = FakeGateway { ConverseOutcome.Failed(FailureKind.ACCESS_DENIED) }
        val run = ConverseRevalidationModelPort(gateway, "m", tuning).revalidate(proposal, null)
        assertFalse(run.result.complete)
    }

    @Test
    fun `usage is unavailable when any call reports none`() {
        val collector = UsageCollector()
        collector.add(TokenUsage(1, 1))
        collector.add(null)
        assertNull(collector.total())
    }

    // ---- judge port --------------------------------------------------------------------------------

    private val rubric = JudgeRubricLoader.load("v1").rubric
    private val subject = JudgeSubject("c1", "ORIGINAL-SECRET", "PROPOSAL-SECRET")

    private fun verdictJson(label: String, perCriterion: String = "PASS") = buildString {
        append("""{"label":"$label","explanation":"ok","criteria":[""")
        append(rubric.criteria.joinToString(",") { """{"criterionId":"${it.id}","label":"$perCriterion","explanation":"e"}""" })
        append("]}")
    }

    @Test
    fun `judge port returns a validated verdict with usage, subject only in the user message`() = runTest {
        val gateway = FakeGateway { completed("```json\n${verdictJson("PASS")}\n```") }
        val result = ConverseJudgePort(gateway, "openai.gpt-oss-120b-1:0", "eu.amazon.nova-pro-v1:0").judge(rubric, subject)
        val verdict = assertIs<JudgeOutcome.Verdict>(result.outcome).verdict
        assertEquals(JudgeLabel.PASS, verdict.label)
        assertEquals(5, result.usage!!.outputTokens)
        val call = gateway.calls.single()
        assertTrue(call.user.contains("ORIGINAL-SECRET") && call.user.contains("PROPOSAL-SECRET"))
        assertFalse(call.system.contains("ORIGINAL-SECRET") || call.system.contains("PROPOSAL-SECRET"))
        assertEquals(0f, call.temperature)
    }

    @Test
    fun `judge failures are structured and never a pass`() = runTest {
        suspend fun outcome(text: String?) = ConverseJudgePort(
            FakeGateway { if (text == null) ConverseOutcome.Failed(FailureKind.TIMEOUT) else completed(text) },
            "openai.gpt-oss-120b-1:0", "eu.amazon.nova-pro-v1:0",
        ).judge(rubric, subject).outcome

        assertEquals(JudgeFailureReason.MODEL_ERROR, assertIs<JudgeOutcome.Failure>(outcome(null)).reason)
        assertEquals(JudgeFailureReason.UNPARSEABLE_OUTPUT, assertIs<JudgeOutcome.Failure>(outcome("I refuse")).reason)
        // Overall PASS contradicting a failing criterion is inconsistent, not a pass.
        assertEquals(JudgeFailureReason.INCONSISTENT_OUTPUT, assertIs<JudgeOutcome.Failure>(outcome(verdictJson("PASS", "FAIL"))).reason)
        // Missing criteria are incomplete.
        val partial = """{"label":"PASS","explanation":"ok","criteria":[{"criterionId":"${rubric.criteria.first().id}","label":"PASS","explanation":"e"}]}"""
        if (rubric.criteria.size > 1) {
            assertEquals(JudgeFailureReason.INCOMPLETE_CRITERIA, assertIs<JudgeOutcome.Failure>(outcome(partial)).reason)
        }
    }

    private val v3 = JudgeRubricLoader.load("v3").rubric

    private fun v3Json(overall: String, amr: String) = buildString {
        append("""{"label":"$overall","explanation":"ok","criteria":[""")
        append(v3.criteria.joinToString(",") { """{"criterionId":"${it.id}","label":"${if (it.id == "ANSWER_MATCHES_REFERENCE") amr else "PASS"}","explanation":"e"}""" })
        append("]}")
    }

    @Test
    fun `NOT_APPLICABLE parses at criterion level, is accepted by v3 and rejected by v1, and is never an overall label`() = runTest {
        suspend fun outcome(rubric: JudgeRubric, text: String) =
            ConverseJudgePort(FakeGateway { completed(text) }, "openai.gpt-oss-120b-1:0", "eu.amazon.nova-pro-v1:0").judge(rubric, subject).outcome

        val accepted = assertIs<JudgeOutcome.Verdict>(outcome(v3, v3Json("PASS", "NOT_APPLICABLE"))).verdict
        assertEquals(JudgeLabel.PASS, accepted.label)
        assertEquals(JudgeCriterionLabel.NOT_APPLICABLE, accepted.criteria.first { it.criterionId == "ANSWER_MATCHES_REFERENCE" }.label)
        val v1Na = verdictJson("PASS").replaceFirst("\"label\":\"PASS\",\"explanation\":\"e\"", "\"label\":\"NOT_APPLICABLE\",\"explanation\":\"e\"")
        assertEquals(JudgeFailureReason.NOT_APPLICABLE_NOT_ALLOWED, assertIs<JudgeOutcome.Failure>(outcome(rubric, v1Na)).reason)
        assertEquals(JudgeFailureReason.UNPARSEABLE_OUTPUT, assertIs<JudgeOutcome.Failure>(outcome(v3, v3Json("NOT_APPLICABLE", "NOT_APPLICABLE"))).reason)
    }

    @Test
    fun `the system prompt renders v3 guidance and the NOT_APPLICABLE rule, and v1 stays without them`() {
        val prompt = ConverseJudgePort.systemPrompt(v3)
        assertTrue(prompt.contains(JudgeRubric.GUIDANCE_HEADING))
        assertTrue(prompt.contains("NOT_APPLICABLE when:"))
        assertTrue(prompt.contains("NOT_APPLICABLE is allowed only for ANSWER_MATCHES_REFERENCE, and never as the overall label."))
        assertTrue(prompt.contains("A supplied chunk that was not retrieved is not evidence."))
        assertFalse(ConverseJudgePort.systemPrompt(rubric).contains("NOT_APPLICABLE"))
    }

    @Test
    fun `the user message shows supplied and retrieved chunk ids side by side when the supplied set is known`() {
        val known = JudgeSubject(
            "c2", "ORIGINAL", "OUTCOME",
            retrievedChunks = listOf(JudgeReferenceChunk("r1", "RETRIEVED-TEXT")),
            suppliedChunkIds = listOf("r1", "s2"),
        )
        val message = ConverseJudgePort.userMessage(known)
        assertTrue(message.contains("<supplied_chunk_ids>r1, s2</supplied_chunk_ids>"))
        assertTrue(message.contains("<retrieved_chunk_ids>r1</retrieved_chunk_ids>"))
        assertTrue(message.contains("<retrieved_chunk id=\"r1\">"))
        val none = ConverseJudgePort.userMessage(known.copy(retrievedChunks = emptyList(), suppliedChunkIds = emptyList()))
        assertTrue(none.contains("<supplied_chunk_ids>none</supplied_chunk_ids>") && none.contains("<retrieved_chunk_ids>none</retrieved_chunk_ids>"))
        assertFalse(ConverseJudgePort.userMessage(subject).contains("supplied_chunk_ids"), "legacy subjects carry no supplied set")
    }

    @Test
    fun `judge port refuses a model from the agent family`() {
        assertFailsWith<IllegalArgumentException> {
            ConverseJudgePort(FakeGateway { error("no") }, "eu.amazon.nova-lite-v1:0", "eu.amazon.nova-pro-v1:0")
        }
    }

    // ---- logging + registration ----------------------------------------------------------------------

    @Test
    fun `logging gateway never logs prompts or model text`() = runTest {
        val logger = LoggerFactory.getLogger("nl.vintik.examspector") as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            val ok = LoggingConverseGateway(FakeGateway { completed("MODEL-CANARY") }, "judge")
            ok.converse(ConverseCall("m", "SYSTEM-CANARY", "USER-CANARY", 1, 0f))
            LoggingConverseGateway(FakeGateway { ConverseOutcome.Failed(FailureKind.THROTTLED) }, "judge")
                .converse(ConverseCall("m", "SYSTEM-CANARY", "USER-CANARY", 1, 0f))
        } finally {
            logger.detachAppender(appender)
        }
        assertTrue(appender.list.isNotEmpty())
        val logged = appender.list.joinToString("\n") { it.formattedMessage }
        listOf("MODEL-CANARY", "SYSTEM-CANARY", "USER-CANARY").forEach { assertFalse(logged.contains(it), "$it was logged") }
    }

    @Test
    fun `all three factories are registered with ServiceLoader`() {
        assertEquals(BedrockReviewModelPortFactory::class, ServiceLoader.load(ReviewModelPortFactory::class.java).single()::class)
        assertEquals(BedrockRevalidationModelPortFactory::class, ServiceLoader.load(RevalidationModelPortFactory::class.java).single()::class)
        assertEquals(BedrockJudgePortFactory::class, ServiceLoader.load(JudgePortFactory::class.java).single()::class)
    }
}
