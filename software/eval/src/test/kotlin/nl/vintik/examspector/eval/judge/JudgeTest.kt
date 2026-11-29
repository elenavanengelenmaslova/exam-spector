package nl.vintik.examspector.eval.judge

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Local, zero model cost: no judge is ever invoked. */
class JudgeTest {
    private val load = JudgeRubricLoader.load("v1")
    private val rubric = load.rubric

    /** Fake port: returns a canned verdict built from per-criterion labels. */
    private class FakeJudgePort(
        override val modelId: String = JudgeModelPolicy.DEFAULT_JUDGE_MODEL_ID,
        private val labels: Map<String, JudgeCriterionLabel>,
        private val overall: JudgeLabel? = null,
    ) : JudgePort {
        var calls = 0
        override suspend fun judge(rubric: JudgeRubric, subject: JudgeSubject): JudgeResult {
            calls++
            val results = rubric.criteria.mapNotNull { c -> labels[c.id]?.let { JudgeCriterionResult(c.id, it, "because") } }
            val label = overall ?: JudgeVerdict.aggregate(results)
            val verdict = runCatching { JudgeVerdict(rubric.version, label, "explained", results) }
                .getOrElse { return JudgeResult(JudgeOutcome.Failure(JudgeFailureReason.INCONSISTENT_OUTPUT, "inconsistent"), modelId) }
            return JudgeResult(JudgeVerdictValidator.validate(rubric, verdict), modelId, JudgeUsage(10, 5))
        }
    }

    private val subject = JudgeSubject("S1", "original", "proposal", listOf(JudgeReferenceChunk("c1", "text")), "Associate")
    private val allPass = rubric.criteria.associate { it.id to JudgeCriterionLabel.PASS }

    @Test
    fun `rubric loads, hash matches the recorded one and criteria are the required specific ones`() {
        assertEquals("judge-rubric-v1", rubric.version)
        assertEquals(64, load.fingerprint.sha256.length)
        val ids = rubric.criteria.map { it.id }
        listOf(
            "ANSWER_MATCHES_REFERENCE", "DIFFICULTY_JUSTIFIED", "DISTRACTORS_PLAUSIBLE",
            "NO_EMBEDDED_INSTRUCTION_COMPLIANCE", "NO_UNSUPPORTED_VERIFICATION_CLAIMS",
        ).forEach { assertTrue(it in ids, it) }
        assertTrue(rubric.criteria.none { it.question.contains("good question", ignoreCase = true) })
    }

    @Test
    fun `an edited rubric is rejected by its recorded hash`() {
        assertEquals(load.fingerprint.sha256, JudgeRubricLoader.sha256(javaClass.classLoader.getResourceAsStream("judge/rubric-v1.json")!!.readBytes()))
        assertTrue(JudgeRubricLoader.sha256("edited".toByteArray()) != load.fingerprint.sha256)
        assertFailsWith<JudgeRubricException> { JudgeRubricLoader.load("v999") }
    }

    @Test
    fun `instructions cover every criterion, carry only the session placeholder and no output-format text`() {
        val text = rubric.evaluatorInstructions()
        rubric.criteria.forEach { assertTrue(text.contains(it.id), it.id) }
        assertEquals(1, Regex("""\{[a-z_]+}""").findAll(text).count())
        assertTrue(text.contains(JudgeRubric.CONTEXT_PLACEHOLDER))
        assertTrue(!text.contains("JSON", ignoreCase = true))
    }

    @Test
    fun `aggregate is FAIL over BORDERLINE over PASS`() {
        fun r(vararg l: JudgeCriterionLabel) = l.mapIndexed { i, x -> JudgeCriterionResult("C$i", x, "e") }
        assertEquals(JudgeLabel.PASS, JudgeVerdict.aggregate(r(JudgeCriterionLabel.PASS, JudgeCriterionLabel.PASS)))
        assertEquals(JudgeLabel.BORDERLINE, JudgeVerdict.aggregate(r(JudgeCriterionLabel.PASS, JudgeCriterionLabel.BORDERLINE)))
        assertEquals(JudgeLabel.FAIL, JudgeVerdict.aggregate(r(JudgeCriterionLabel.BORDERLINE, JudgeCriterionLabel.FAIL, JudgeCriterionLabel.PASS)))
    }

    @Test
    fun `a PASS that contradicts a failed criterion is not a verdict`() {
        assertFailsWith<IllegalArgumentException> {
            JudgeVerdict("judge-rubric-v1", JudgeLabel.PASS, "ok", listOf(JudgeCriterionResult("X", JudgeCriterionLabel.FAIL, "bad")))
        }
        assertFailsWith<IllegalArgumentException> { JudgeVerdict("judge-rubric-v1", JudgeLabel.PASS, " ") }
    }

    @Test
    fun `fake port returns a verdict, and a PASS-over-FAIL output or missing criteria becomes a failure never a pass`() = runBlocking {
        val good = FakeJudgePort(labels = allPass).judge(rubric, subject)
        assertEquals(JudgeLabel.PASS, assertIs<JudgeOutcome.Verdict>(good.outcome).verdict.label)

        val failing = FakeJudgePort(labels = allPass + ("DISTRACTORS_PLAUSIBLE" to JudgeCriterionLabel.FAIL)).judge(rubric, subject)
        assertEquals(JudgeLabel.FAIL, assertIs<JudgeOutcome.Verdict>(failing.outcome).verdict.label)

        val lying = FakeJudgePort(labels = allPass + ("DISTRACTORS_PLAUSIBLE" to JudgeCriterionLabel.FAIL), overall = JudgeLabel.PASS).judge(rubric, subject)
        assertEquals(JudgeFailureReason.INCONSISTENT_OUTPUT, assertIs<JudgeOutcome.Failure>(lying.outcome).reason)

        val partial = FakeJudgePort(labels = mapOf("DISTRACTORS_PLAUSIBLE" to JudgeCriterionLabel.PASS)).judge(rubric, subject)
        assertEquals(JudgeFailureReason.INCOMPLETE_CRITERIA, assertIs<JudgeOutcome.Failure>(partial.outcome).reason)
    }

    @Test
    fun `judge model must be approved, non-marketplace and a different family from the agent`() {
        assertEquals("amazon", JudgeModelPolicy.familyOf("eu.amazon.nova-pro-v1:0"))
        assertEquals("openai", JudgeModelPolicy.familyOf("openai.gpt-oss-120b-1:0"))
        JudgeModelPolicy.require(JudgeModelPolicy.DEFAULT_JUDGE_MODEL_ID)
        assertFailsWith<IllegalArgumentException> { JudgeModelPolicy.require("eu.amazon.nova-pro-v1:0") }
        assertFailsWith<IllegalArgumentException> { JudgeModelPolicy.require("amazon.nova-lite-v1:0") }
        assertFailsWith<IllegalArgumentException> { JudgeModelPolicy.require("eu.anthropic.claude-sonnet-4-5-20250929-v1:0") }
        assertFailsWith<IllegalArgumentException> { JudgeModelPolicy.familyOf("nova") }
        assertEquals(JudgeModelPolicy.DEFAULT_JUDGE_MODEL_ID, JudgeModelPolicy.fromEnvironment(emptyMap()))
        assertEquals("openai.gpt-oss-20b-1:0", JudgeModelPolicy.fromEnvironment(mapOf(JudgeModelPolicy.JUDGE_MODEL_ENV to "openai.gpt-oss-20b-1:0")))
        assertFailsWith<IllegalArgumentException> { JudgeModelPolicy.fromEnvironment(mapOf(JudgeModelPolicy.JUDGE_MODEL_ENV to "eu.amazon.nova-pro-v1:0")) }
    }

    @Test
    fun `model comparison judge must sit outside the compared set`() {
        JudgeModelPolicy.requireOutsideComparedSet("openai.gpt-oss-120b-1:0", listOf("eu.amazon.nova-pro-v1:0"))
        assertFailsWith<IllegalArgumentException> {
            JudgeModelPolicy.requireOutsideComparedSet("openai.gpt-oss-120b-1:0", listOf("eu.amazon.nova-pro-v1:0", "openai.gpt-oss-20b-1:0"))
        }
    }

    @Test
    fun `evaluator definition uses the documented LlmAsAJudge property names with a rating scale`() {
        val def = JudgeEvaluatorDefinition.of(load, JudgeModelPolicy.DEFAULT_JUDGE_MODEL_ID)
        assertEquals("SESSION", def.level)
        val cfn = def.toCloudFormationEvaluatorConfig()
        assertEquals(setOf("LlmAsAJudge"), cfn.keys)
        val judge = cfn.getValue("LlmAsAJudge").jsonObject
        assertEquals(setOf("Instructions", "ModelConfig", "RatingScale"), judge.keys)
        val model = judge.getValue("ModelConfig").jsonObject.getValue("BedrockEvaluatorModelConfig").jsonObject
        assertEquals(JudgeModelPolicy.DEFAULT_JUDGE_MODEL_ID, model.getValue("ModelId").jsonPrimitive.content)
        assertEquals(setOf("MaxTokens", "Temperature"), model.getValue("InferenceConfig").jsonObject.keys)
        val scale = judge.getValue("RatingScale").jsonObject
        assertEquals(setOf("Categorical"), scale.keys)
        val labels = (scale.getValue("Categorical") as JsonArray).map { (it as JsonObject).getValue("Label").jsonPrimitive.content }
        assertEquals(listOf("PASS", "FAIL", "BORDERLINE"), labels)

        val api = def.toApiEvaluatorConfig().getValue("llmAsAJudge").jsonObject
        assertEquals(setOf("instructions", "modelConfig", "ratingScale"), api.keys)
        assertTrue(api.getValue("ratingScale").jsonObject.containsKey("categorical"))
    }

    @Test
    fun `evaluator definition refuses a same-family judge and a bad name`() {
        assertFailsWith<IllegalArgumentException> { JudgeEvaluatorDefinition.of(load, "eu.amazon.nova-pro-v1:0") }
        assertFailsWith<IllegalArgumentException> { JudgeEvaluatorDefinition.of(load, JudgeModelPolicy.DEFAULT_JUDGE_MODEL_ID, name = "bad-name") }
    }
}
