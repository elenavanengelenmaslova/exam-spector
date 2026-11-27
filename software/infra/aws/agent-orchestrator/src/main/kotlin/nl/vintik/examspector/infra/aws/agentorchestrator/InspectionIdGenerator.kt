package nl.vintik.examspector.infra.aws.agentorchestrator

import nl.vintik.examspector.agent.application.port.InspectionId
import java.security.SecureRandom
import java.util.Base64

/**
 * Generates an unguessable [InspectionId] (Req 6.1): [BYTES] bytes (192 bits, above the 128-bit minimum)
 * from a [SecureRandom], base64url-encoded without padding. The result is [ENCODED_LENGTH] characters from
 * `[A-Za-z0-9_-]`, matching the `[A-Za-z0-9_-]{22,64}` Inspection_Id format the tools and policy accept.
 *
 * The `SecureRandom` is created lazily on first use, not at construction, so no random state is captured
 * in a SnapStart snapshot.
 */
internal class InspectionIdGenerator(randomSupplier: () -> SecureRandom = ::SecureRandom) : () -> InspectionId {

    private val random by lazy(randomSupplier)

    override fun invoke(): InspectionId {
        val bytes = ByteArray(BYTES).also(random::nextBytes)
        return InspectionId(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes))
    }

    companion object {
        const val BYTES = 24
        const val ENCODED_LENGTH = 32

        /** The Inspection_Id format shared with the `fetch_reference_chunk` tool and the Gateway policy. */
        val FORMAT = Regex("^[A-Za-z0-9_-]{22,64}$")
    }
}
