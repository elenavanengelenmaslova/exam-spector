package nl.vintik.examspector.eval.harness

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Local, zero cost. */
class EvaluatorIdMapTest {
    private val name = "ExamSpector_ReviewPerformed"

    @Test
    fun `a well-formed mapping parses and reports what is missing`() {
        val map = EvaluatorIdMap.parse("$name=$name-AbCdEfGh12").getOrThrow()
        assertEquals(mapOf(name to "$name-AbCdEfGh12"), map)
        assertEquals(EvaluatorIdMap.customNames().size - 1, EvaluatorIdMap.missing(map).size)
    }

    @Test
    fun `malformed, unknown, foreign, bare-name and duplicate entries are rejected without echoing values`() {
        listOf(
            "garbage",
            "=x",
            "Unknown_Name=Unknown_Name-AbCdEfGh12",
            "$name=$name",
            "$name=ExamSpector_OriginalUnchanged-AbCdEfGh12",
            "$name=$name-AbCdEfGh12,$name=$name-ZZZZZZZZZZ",
        ).forEach { raw ->
            val result = EvaluatorIdMap.parse(raw)
            assertTrue(result.isFailure, raw)
            assertTrue(!result.exceptionOrNull()!!.message!!.contains("AbCdEfGh12"), "message must not echo ids")
        }
    }

    @Test
    fun `an empty or absent mapping parses to nothing`() {
        assertEquals(emptyMap(), EvaluatorIdMap.parse(null).getOrThrow())
        assertEquals(emptyMap(), EvaluatorIdMap.parse("  ").getOrThrow())
    }

    @Test
    fun `deployed ids map back to catalog names and everything else is left alone`() {
        assertEquals(name, EvaluatorIdMap.canonicalName("$name-AbCdEfGh12"))
        assertEquals("Builtin.GoalSuccessRate", EvaluatorIdMap.canonicalName("Builtin.GoalSuccessRate"))
        assertEquals("Other_Thing-AbCdEfGh12", EvaluatorIdMap.canonicalName("Other_Thing-AbCdEfGh12"))
        assertEquals(name, EvaluatorIdMap.canonicalName(name))
    }
}
