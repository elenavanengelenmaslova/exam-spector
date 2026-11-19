package nl.vintik.questiondoctor.infra.aws.api.handler

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestHandler
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyResponseEvent
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.runBlocking
import nl.vintik.questiondoctor.application.usecase.ReviewOutcome
import nl.vintik.questiondoctor.application.usecase.ReviewQuestionUseCase
import nl.vintik.questiondoctor.domain.model.QuestionUnderReview
import nl.vintik.questiondoctor.domain.model.ReviewReport
import nl.vintik.questiondoctor.infra.aws.api.KoinBootstrap
import nl.vintik.questiondoctor.infra.aws.api.dto.ReviewRequest
import nl.vintik.questiondoctor.infra.aws.api.error.ErrorResponder
import nl.vintik.questiondoctor.infra.aws.api.mapping.RequestMapper
import nl.vintik.questiondoctor.infra.aws.api.runtime.ReviewPriming
import nl.vintik.questiondoctor.infra.aws.api.serialization.encodeReviewReport
import nl.vintik.questiondoctor.infra.aws.api.serialization.reviewJson
import nl.vintik.questiondoctor.infra.aws.api.validation.ReviewRequestValidator
import nl.vintik.questiondoctor.infra.aws.api.validation.ValidationResult
import nl.vintik.questiondoctor.infra.aws.core.config.KillSwitchGate
import org.crac.Core
import org.koin.core.component.KoinComponent
import java.util.UUID

private val logger = KotlinLogging.logger {}

/**
 * API Gateway Lambda handler for `POST /v1/reviews`.
 *
 * Runs the fixed, short-circuiting pipeline from the design's Architecture section, in normative order:
 *
 * 1. **Media type** — a `Content-Type` whose media type is not `application/json` => `415`, checked
 *    first so a wrong content type never reaches the parser (R1.2).
 * 2. **Kill switch** — [KillSwitchGate.aiReviewEnabled] `false` => `503`, before parse/validate/map so
 *    a disabled service does no work and makes zero Bedrock calls (R8.1, R8.2).
 * 3. **Parse** — decode the body with the shared [reviewJson]; a decode failure => `400` parse error
 *    and the validator is never called (R1.3, R1.7, R9.2).
 * 4. **Validate** — [ReviewRequestValidator.validate]; the first field failure => `400` with a
 *    field-naming message and the use case is never called (R9.4, R10.4, R10.5).
 * 5. **Map** — [RequestMapper.toDomain] onto the domain [QuestionUnderReview].
 * 6. **Invoke** — [ReviewQuestionUseCase.execute] bridged from `suspend` via [runBlocking].
 * 7. **Serialize** — encode the [ReviewReport] via the `explicitNulls = false` [reviewJson]; any
 *    serialization throwable => `500` with no partial report and no internal detail (R7.7, R9.3).
 *
 * Any uncaught throwable anywhere in the pipeline is caught at the outermost level and mapped to a
 * fixed generic `500` (R9.3) — exception text, stack traces, and class names never reach the caller.
 *
 * Logging is content-free (R11.2): only a generated request id, the applicable dimension names,
 * verdicts, and timing/metrics are logged — never stem, options, explanations, exam context, or
 * reference material.
 *
 * Heavy initialisation (Koin graph + use-case resolution + serializer warm-up) runs in the constructor
 * so it is captured in the published-version SnapStart snapshot rather than paid on first request; a
 * [ReviewPriming] resource is registered with the CRaC global context for the same reason.
 */
class ReviewHandler :
    RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent>,
    KoinComponent {

    private val reviewQuestion: ReviewQuestionUseCase

    init {
        // Heavy init at construction time so the SnapStart snapshot (ApplyOn: PublishedVersions)
        // captures a fully-initialised context instead of paying the cost on first request.
        KoinBootstrap.init()
        reviewQuestion = getKoin().get()
        Core.getGlobalContext().register(ReviewPriming(::warmUp))
    }

    /**
     * Forces lazily-initialised scaffolding to initialise and warms serializer reflection. Captures no
     * per-request state (no credentials, clocks, random seeds, or caller data) — only framework/client
     * scaffolding — so the SnapStart snapshot stays safe and content-free (R11.1).
     */
    private fun warmUp() {
        encodeReviewReport(ReviewReport(assessments = emptyList()))
    }

    override fun handleRequest(
        input: APIGatewayProxyRequestEvent,
        context: Context,
    ): APIGatewayProxyResponseEvent {
        val requestId = UUID.randomUUID().toString()
        val startedAtNanos = System.nanoTime()
        return runCatching { process(input, requestId, startedAtNanos) }
            .getOrElse { throwable ->
                // Log the exception TYPE only — never the throwable itself. Passing the throwable would
                // render its message and stack trace, which may embed caller payload (e.g. a downstream
                // error quoting the stem), violating the content-free logging rule (R11.2, Property 18).
                logger.error {
                    "Unhandled fault handling review requestId=$requestId " +
                        "exceptionType=${throwable.javaClass.name}"
                }
                ErrorResponder.error(HTTP_INTERNAL_ERROR, GENERIC_ERROR_MESSAGE)
            }
    }

    private fun process(
        input: APIGatewayProxyRequestEvent,
        requestId: String,
        startedAtNanos: Long,
    ): APIGatewayProxyResponseEvent {
        // 1. Media type.
        if (!isJsonMediaType(input.headers)) {
            logger.info { "Rejected unsupported media type requestId=$requestId" }
            return ErrorResponder.error(HTTP_UNSUPPORTED_MEDIA_TYPE, UNSUPPORTED_MEDIA_TYPE_MESSAGE)
        }

        // 2. Kill switch — before any parse/validate/map/invoke so zero Bedrock calls happen.
        if (!KillSwitchGate.aiReviewEnabled()) {
            logger.info { "AI review disabled by kill switch requestId=$requestId" }
            return ErrorResponder.error(HTTP_SERVICE_UNAVAILABLE, SERVICE_UNAVAILABLE_MESSAGE)
        }

        // 3. Parse — a decode failure short-circuits before validation.
        val request = runCatching { reviewJson.decodeFromString<ReviewRequest>(input.body.orEmpty()) }
            .getOrElse { parseError ->
                // Log the parse-failure TYPE only — a kotlinx.serialization error message can quote the
                // malformed request body (caller payload), so the throwable must not reach the log.
                logger.info {
                    "Rejected malformed request body requestId=$requestId " +
                        "exceptionType=${parseError.javaClass.name}"
                }
                return ErrorResponder.error(HTTP_BAD_REQUEST, PARSE_ERROR_MESSAGE)
            }

        // 4. Validate — the use case is never called on a validation failure.
        val validated = when (val result = ReviewRequestValidator.validate(request)) {
            is ValidationResult.Invalid -> {
                logger.info { "Rejected invalid request requestId=$requestId" }
                return ErrorResponder.error(HTTP_BAD_REQUEST, result.message)
            }

            is ValidationResult.Valid -> result.request
        }

        // 5. Map DTO -> domain.
        val question: QuestionUnderReview = RequestMapper.toDomain(validated)

        // 6. Invoke the review use case (bridged from suspend). A structurally invalid question is
        //    rejected deterministically before any Bedrock call and maps to a 400 (R9.4); a valid one
        //    yields the per-dimension report.
        return when (val outcome = runBlocking { reviewQuestion.execute(question) }) {
            is ReviewOutcome.StructurallyRejected ->
                respondStructurallyRejected(outcome, requestId)

            is ReviewOutcome.Reviewed ->
                respondReviewed(outcome.report, requestId, startedAtNanos)
        }
    }

    /**
     * Maps a structural rejection to a `400` with the content-free violation messages (which name
     * rules, counts, and positions). The use case made zero Bedrock calls to reach this (R1.1, R9.4).
     */
    private fun respondStructurallyRejected(
        outcome: ReviewOutcome.StructurallyRejected,
        requestId: String,
    ): APIGatewayProxyResponseEvent {
        // Log only the violation CODES — never the messages, which may name a duplicated option id or
        // text value (R11.2).
        val codes = outcome.violations.joinToString(",") { it.code.name }
        logger.info { "Rejected structurally invalid question requestId=$requestId codes=[$codes]" }
        val message = outcome.violations.joinToString(" ") { it.message }
        return ErrorResponder.error(HTTP_BAD_REQUEST, message)
    }

    /** Serializes a completed report; any serialization failure is a `500` with no partial report. */
    private fun respondReviewed(
        report: ReviewReport,
        requestId: String,
        startedAtNanos: Long,
    ): APIGatewayProxyResponseEvent {
        // 7. Serialize — any failure here is a 500 with no partial report.
        val body = runCatching { encodeReviewReport(report) }
            .getOrElse { serializationError ->
                logger.error(serializationError) {
                    "Failed to serialize review report requestId=$requestId"
                }
                return ErrorResponder.error(HTTP_INTERNAL_ERROR, GENERIC_ERROR_MESSAGE)
            }

        logCompletion(requestId, report, startedAtNanos)
        return APIGatewayProxyResponseEvent()
            .withStatusCode(HTTP_OK)
            .withHeaders(mapOf("Content-Type" to "application/json"))
            .withBody(body)
    }

    /** Logs only ids, dimension names, verdicts, and timing — never any payload content (R11.2). */
    private fun logCompletion(requestId: String, report: ReviewReport, startedAtNanos: Long) {
        val elapsedMillis = (System.nanoTime() - startedAtNanos) / 1_000_000
        val dimensions = report.assessments.joinToString(",") { it.dimension.name }
        val verdicts = report.assessments.joinToString(",") { "${it.dimension.name}=${it.verdict.name}" }
        logger.info {
            "Completed review requestId=$requestId dimensions=[$dimensions] verdicts=[$verdicts] " +
                "elapsedMs=$elapsedMillis"
        }
    }

    /**
     * Reads `Content-Type` case-insensitively, strips any `; charset=…` (or other) parameter, and
     * compares the bare media type to `application/json` (R1.2).
     */
    private fun isJsonMediaType(headers: Map<String, String>?): Boolean {
        val contentType = headers
            ?.entries
            ?.firstOrNull { it.key.equals(CONTENT_TYPE_HEADER, ignoreCase = true) }
            ?.value
            ?: return false
        val mediaType = contentType.substringBefore(';').trim().lowercase()
        return mediaType == JSON_MEDIA_TYPE
    }

    private companion object {
        const val HTTP_OK = 200
        const val HTTP_BAD_REQUEST = 400
        const val HTTP_UNSUPPORTED_MEDIA_TYPE = 415
        const val HTTP_INTERNAL_ERROR = 500
        const val HTTP_SERVICE_UNAVAILABLE = 503

        const val CONTENT_TYPE_HEADER = "Content-Type"
        const val JSON_MEDIA_TYPE = "application/json"

        const val PARSE_ERROR_MESSAGE = "The request body is not valid JSON."
        const val UNSUPPORTED_MEDIA_TYPE_MESSAGE = "The request must use Content-Type: application/json."
        const val SERVICE_UNAVAILABLE_MESSAGE = "The review service is currently unavailable."
        const val GENERIC_ERROR_MESSAGE = "The review could not be completed."
    }
}
