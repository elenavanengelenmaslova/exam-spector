package nl.vintik.examspector.infra.aws.agentorchestrator

import nl.vintik.examspector.agent.application.port.AgentSession
import nl.vintik.examspector.agent.application.port.InspectionId
import java.security.SecureRandom
import java.util.UUID

/**
 * Generates the server-owned [AgentSession] for one Inspection (Req 10.3, 10.4). Never caller-supplied.
 *
 * - `runtimeSessionId` = `insp-` + 32 hex chars from a [SecureRandom] + `-` + a random UUID (42 + 36 chars,
 *   comfortably above the 33-character minimum).
 *
 * The `SecureRandom` is created lazily on first use, not at construction, so no random state is captured
 * in a SnapStart snapshot.
 */
internal class SessionIdGenerator(
    randomSupplier: () -> SecureRandom = ::SecureRandom,
    private val uuidSupplier: () -> UUID = UUID::randomUUID,
) {

    private val random by lazy(randomSupplier)

    fun generate(inspectionId: InspectionId): AgentSession {
        val hex = ByteArray(HEX_BYTES).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        return AgentSession(
            inspectionId = inspectionId,
            runtimeSessionId = "$PREFIX$hex-${uuidSupplier()}",
        )
    }

    companion object {
        const val PREFIX = "insp-"
        const val HEX_BYTES = 16

        val RUNTIME_FORMAT = Regex("^insp-[0-9a-f]{32}-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    }
}
