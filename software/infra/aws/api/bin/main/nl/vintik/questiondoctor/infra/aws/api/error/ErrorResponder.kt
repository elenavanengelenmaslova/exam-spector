package nl.vintik.questiondoctor.infra.aws.api.error

import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyResponseEvent
import nl.vintik.questiondoctor.infra.aws.api.dto.ErrorResponse
import nl.vintik.questiondoctor.infra.aws.api.serialization.reviewJson

/**
 * Centralizes the `{"error": "<message>"}` envelope and the `Content-Type: application/json` header so
 * every in-Lambda exit (400, 415, 500, 503) uses one shape (R9.1, R1.6).
 *
 * The caller supplies only a safe, human-readable [message]: exception text, stack traces, class names,
 * and raw model errors must never reach here — internal detail is logged server-side and callers get a
 * fixed generic message instead (R9.3, R11).
 *
 * The body is serialized through the shared [reviewJson] configuration so request parsing and every
 * response share one `Json` instance and cannot drift apart.
 */
internal object ErrorResponder {

    /** Builds a `{"error": <message>}` response with the given [status] and the JSON content type. */
    fun error(status: Int, message: String): APIGatewayProxyResponseEvent =
        APIGatewayProxyResponseEvent()
            .withStatusCode(status)
            .withHeaders(mapOf("Content-Type" to "application/json"))
            .withBody(reviewJson.encodeToString(ErrorResponse(message)))
}
