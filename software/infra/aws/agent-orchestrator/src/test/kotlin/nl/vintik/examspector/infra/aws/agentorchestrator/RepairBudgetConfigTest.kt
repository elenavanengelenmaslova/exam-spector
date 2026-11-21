package nl.vintik.examspector.infra.aws.agentorchestrator

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RepairBudgetConfigTest {
    @Test
    fun `default is 3 when the variable is absent or blank`() {
        assertEquals(3, RepairBudgetConfig.fromEnvironment(emptyMap()).maxAttempts)
        assertEquals(3, RepairBudgetConfig.fromEnvironment(mapOf("REPAIR_MAX_ATTEMPTS" to " ")).maxAttempts)
    }

    @Test
    fun `a configured value is used and a bad one fails fast`() {
        assertEquals(5, RepairBudgetConfig.fromEnvironment(mapOf("REPAIR_MAX_ATTEMPTS" to "5")).maxAttempts)
        assertFailsWith<IllegalArgumentException> {
            RepairBudgetConfig.fromEnvironment(mapOf("REPAIR_MAX_ATTEMPTS" to "many"))
        }
        assertFailsWith<IllegalArgumentException> {
            RepairBudgetConfig.fromEnvironment(mapOf("REPAIR_MAX_ATTEMPTS" to "-1"))
        }
    }
}
