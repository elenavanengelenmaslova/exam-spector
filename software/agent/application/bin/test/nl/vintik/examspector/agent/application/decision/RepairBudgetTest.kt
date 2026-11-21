package nl.vintik.examspector.agent.application.decision

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RepairBudgetTest {
    @Test
    fun `last allowed attempt is permitted and consuming it exhausts the budget`() {
        val budget = RepairBudget(maxAttempts = 3, attemptsMade = 2)
        assertTrue(budget.permitsAnother)
        val after = budget.consume()
        assertEquals(3, after.attemptsMade)
        assertFalse(after.permitsAnother)
    }

    @Test
    fun `one past the budget is not permitted and cannot be consumed`() {
        val budget = RepairBudget(maxAttempts = 3, attemptsMade = 3)
        assertFalse(budget.permitsAnother)
        assertFailsWith<IllegalStateException> { budget.consume() }
    }

    @Test
    fun `zero budget never permits an attempt`() {
        val budget = RepairBudget(maxAttempts = 0, attemptsMade = 0)
        assertFalse(budget.permitsAnother)
        assertFailsWith<IllegalStateException> { budget.consume() }
    }

    @Test
    fun `negative values are rejected`() {
        assertFailsWith<IllegalArgumentException> { RepairBudget(maxAttempts = -1, attemptsMade = 0) }
        assertFailsWith<IllegalArgumentException> { RepairBudget(maxAttempts = 1, attemptsMade = -1) }
    }
}
