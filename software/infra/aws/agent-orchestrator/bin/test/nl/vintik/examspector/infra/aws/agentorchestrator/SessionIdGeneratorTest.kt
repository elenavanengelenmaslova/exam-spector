package nl.vintik.examspector.infra.aws.agentorchestrator

import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.IntRange
import nl.vintik.examspector.agent.application.port.AgentSession
import nl.vintik.examspector.agent.application.port.InspectionId
import java.security.SecureRandom
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SessionIdGeneratorTest {

    private val inspectionId = InspectionId("abcdefghijklmnopqrstuv")

    @Test
    fun `runtime session id is at least 33 characters and well formed`() {
        val session = SessionIdGenerator().generate(inspectionId)

        assertTrue(session.runtimeSessionId.length >= AgentSession.MIN_SESSION_ID_LENGTH)
        assertTrue(SessionIdGenerator.RUNTIME_FORMAT.matches(session.runtimeSessionId))
        assertEquals(inspectionId, session.inspectionId)
    }

    @Test
    fun `random state is not created at construction`() {
        var created = 0
        val generator = SessionIdGenerator(randomSupplier = { created++; SecureRandom() })

        assertEquals(0, created)
        generator.generate(inspectionId)
        generator.generate(inspectionId)
        assertEquals(1, created)
    }

    /**
     * Feature: 01-foundation-and-harness, Property 10: session ids are long, well formed and fresh.
     * **Validates: Requirements 10.3, 10.4**
     */
    @Property(tries = 200)
    fun `Property 10 - session ids are fresh, long and well formed`(@ForAll @IntRange(min = 2, max = 30) count: Int) {
        val generator = SessionIdGenerator()
        val sessions = List(count) { generator.generate(inspectionId) }

        sessions.forEach {
            assertTrue(it.runtimeSessionId.length >= 33)
            assertTrue(SessionIdGenerator.RUNTIME_FORMAT.matches(it.runtimeSessionId))
        }
        assertEquals(count, sessions.map { it.runtimeSessionId }.toSet().size)
    }
}
