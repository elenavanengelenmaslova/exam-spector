package nl.vintik.examspector.agent.application.decision

import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.IntRange
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class RepairBudgetBoundaryProperty {
    /**
     * Property 4: Repair budget boundary.
     * **Validates: Requirements 5.7**
     */
    @Property(tries = 200)
    fun `permitsAnother holds exactly when attemptsMade is below maxAttempts`(
        @ForAll @IntRange(min = 0, max = 1000) maxAttempts: Int,
        @ForAll @IntRange(min = 0, max = 1000) attemptsMade: Int,
    ) {
        assertEquals(attemptsMade < maxAttempts, RepairBudget(maxAttempts, attemptsMade).permitsAnother)
    }

    /** **Validates: Requirements 5.7** */
    @Property(tries = 100)
    fun `zero budget never permits another attempt`(
        @ForAll @IntRange(min = 0, max = 1000) attemptsMade: Int,
    ) {
        assertFalse(RepairBudget(maxAttempts = 0, attemptsMade = attemptsMade).permitsAnother)
    }
}
