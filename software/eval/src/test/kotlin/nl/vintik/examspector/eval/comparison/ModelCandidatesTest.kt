package nl.vintik.examspector.eval.comparison

import nl.vintik.examspector.eval.judge.JudgeModelPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Local, zero model cost. */
class ModelCandidatesTest {
    private val nova = "eu.amazon.nova-pro-v1:0"
    private val novaLite = "amazon.nova-lite-v1:0"
    private val gpt = "openai.gpt-oss-120b-1:0"

    @Test
    fun `parses a list of candidates with a judge outside their family`() {
        val sel = ModelCandidates.parse(" $nova , $novaLite ", gpt)
        assertEquals(listOf(nova, novaLite), sel.modelIds)
        assertEquals(gpt, sel.judgeModelId)
    }

    @Test
    fun `unset list defaults to the approved set, which the default judge then rejects`() {
        assertEquals(listOf(nova, gpt), ModelCandidates.DEFAULT_CANDIDATE_MODEL_IDS)
        assertFailsWith<IllegalArgumentException> { ModelCandidates.fromEnvironment(emptyMap()) }
    }

    @Test
    fun `environment judge override is honoured and validated`() {
        val env = mapOf(
            ModelCandidates.CANDIDATES_ENV to "$nova,$novaLite",
            JudgeModelPolicy.JUDGE_MODEL_ENV to "openai.gpt-oss-20b-1:0",
        )
        assertEquals("openai.gpt-oss-20b-1:0", ModelCandidates.fromEnvironment(env).judgeModelId)
        assertEquals(gpt, ModelCandidates.fromEnvironment(env - JudgeModelPolicy.JUDGE_MODEL_ENV).judgeModelId)
        assertFailsWith<IllegalArgumentException> {
            ModelCandidates.fromEnvironment(env + (JudgeModelPolicy.JUDGE_MODEL_ENV to nova))
        }
    }

    @Test
    fun `rejects empty, blank-entry, single, duplicate and non-approved lists`() {
        listOf("", "  ", "$nova,", ",$novaLite", nova, "$nova,$nova", "$nova,${nova.uppercase()}",
            "$nova,eu.anthropic.claude-sonnet-4-5-20250929-v1:0", "$nova,nova").forEach {
            assertFailsWith<IllegalArgumentException>("'$it'") { ModelCandidates.parse(it, gpt) }
        }
    }

    @Test
    fun `rejects a judge inside the compared families or from an unapproved family`() {
        assertFailsWith<IllegalArgumentException> { ModelCandidates.parse("$nova,$gpt", gpt) }
        assertFailsWith<IllegalArgumentException> { ModelCandidates.parse("$nova,$novaLite", "amazon.nova-micro-v1:0") }
        assertFailsWith<IllegalArgumentException> { ModelCandidates.parse("$nova,$novaLite", "anthropic.claude-x-v1:0") }
        assertFailsWith<IllegalArgumentException> { ModelCandidates.parse("$nova,$novaLite", " ") }
    }
}
