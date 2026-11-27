package nl.vintik.examspector.eval.harness

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Local, zero cost: the first-run preconditions are a pure function of the environment. */
class FirstRunGateTest {
    private val deployed = EvaluatorIdMap.customNames().joinToString(",") { "$it=$it-AbCdEfGh12" }

    private val ok = mapOf(
        "EVAL_EVALUATOR_IDS" to deployed,
        "EVAL_AGENT_ENABLED" to "true",
        "EVAL_SCENARIO" to "SCN-001",
        "EVAL_ITERATIONS" to "1",
        "EVAL_API_BASE_URL" to "https://abc.execute-api.eu-west-1.amazonaws.com/prod",
    )

    @Test
    fun `the exact first-run environment is accepted`() {
        assertEquals(emptyList(), FirstRunGate.problems(ok))
        assertNull(FirstRunGate.refusal(ok))
    }

    @Test
    fun `an empty environment is refused with every missing setting named and no value echoed`() {
        val message = assertNotNull(FirstRunGate.refusal(emptyMap()))
        listOf("EVAL_AGENT_ENABLED", "EVAL_SCENARIO", "EVAL_ITERATIONS", "EVAL_API_BASE_URL", "EVAL_EVALUATOR_IDS").forEach { assertTrue(it in message, it) }
        assertTrue("Nothing was called" in message)
    }

    @Test
    fun `default selection, other scenarios, more repeats, groups and insecure URLs are refused`() {
        listOf(
            ok - "EVAL_SCENARIO",
            ok + ("EVAL_SCENARIO" to "ADV-001"),
            ok + ("EVAL_SCENARIO" to "scn-001 "),
            ok - "EVAL_ITERATIONS",
            ok + ("EVAL_ITERATIONS" to "3"),
            ok + ("EVAL_ITERATIONS" to "abc"),
            ok + ("EVAL_AGENT_ENABLED" to "yes"),
            ok + ("EVAL_API_BASE_URL" to "http://insecure"),
            ok + ("EVAL_GROUP" to "ADVERSARIAL"),
            ok - "EVAL_EVALUATOR_IDS",
            ok + ("EVAL_EVALUATOR_IDS" to "ExamSpector_ReviewPerformed=ExamSpector_ReviewPerformed-AbCdEfGh12"),
            ok + ("EVAL_EVALUATOR_IDS" to "garbage"),
        ).forEach { env -> assertTrue(FirstRunGate.problems(env).isNotEmpty(), env.toString()) }
    }
}
