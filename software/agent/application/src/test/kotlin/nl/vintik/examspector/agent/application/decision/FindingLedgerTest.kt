package nl.vintik.examspector.agent.application.decision

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import nl.vintik.examspector.agent.domain.model.Finding

class FindingLedgerTest {
    private fun finding(text: String, resolved: Boolean) = Finding(null, text, resolved, "r")

    @Test
    fun `add returns a new ledger and leaves the original unchanged`() {
        val empty = FindingLedger()
        val one = empty.add(finding("a", false))
        assertTrue(empty.all().isEmpty())
        assertEquals(1, one.all().size)
    }

    @Test
    fun `unresolved returns only unresolved findings in order`() {
        val ledger = FindingLedger()
            .add(finding("a", false))
            .add(finding("b", true))
            .add(finding("c", false))
        assertEquals(listOf("a", "c"), ledger.unresolved().map { it.finding })
    }
}
