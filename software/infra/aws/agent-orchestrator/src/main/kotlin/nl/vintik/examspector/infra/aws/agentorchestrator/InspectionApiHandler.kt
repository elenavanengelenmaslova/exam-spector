package nl.vintik.examspector.infra.aws.agentorchestrator

import aws.sdk.kotlin.services.dynamodb.DynamoDbClient
import aws.sdk.kotlin.services.lambda.LambdaClient
import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestHandler
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyRequestEvent
import com.amazonaws.services.lambda.runtime.events.APIGatewayProxyResponseEvent
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.runBlocking
import nl.vintik.examspector.agent.application.port.Inspection
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.InspectionSnapshot
import nl.vintik.examspector.agent.application.port.InspectionStatus
import nl.vintik.examspector.agent.application.port.ReferenceChunkPort
import nl.vintik.examspector.agent.application.port.RepairStorePort
import nl.vintik.examspector.infra.aws.agentstore.DynamoReferenceChunkStore
import nl.vintik.examspector.infra.aws.agentstore.DynamoRepairStore
import nl.vintik.examspector.infra.aws.agentstore.InspectionStoreConfig
import org.crac.Core
import java.util.UUID

private val logger = KotlinLogging.logger {}

/**
 * API Gateway Lambda handler for `POST /v1/inspections` and `GET /v1/inspections/{inspectionId}`.
 *
 * `POST` (Req 6.1, 6.2, 9.1, 9.8, 10.1, 10.2), in normative order:
 *
 * 1. media type must be `application/json` (415 otherwise);
 * 2. decode with [inspectionJson]; the request DTO declares no Harness_Override field and the decoder
 *    ignores unknown keys, so an override can never reach the harness;
 * 3. validate **before anything is persisted**: a failure is a `400` with nothing written and the runner
 *    never invoked;
 * 4. generate the Inspection_Id (192 bits from a `SecureRandom`);
 * 5. write the Inspection and its chunks through the store port; the adapter stamps `expiresAt`;
 * 6. invoke the runner asynchronously (`InvocationType=Event`); automatic retries are disabled on the
 *    function, not here;
 * 7. `202 {"inspectionId", "status": "ACCEPTED"}`.
 *
 * `GET`: unknown or malformed id => `404`; unfinished => status only; completed => status and report;
 * failed => status and the fixed failure reason.
 *
 * Any uncaught throwable becomes a fixed generic `500`; only the exception type is logged. Logs carry the
 * inspection id, status values, counts and a request id, never question, option, context or chunk text.
 *
 * Wiring is built at construction so a SnapStart snapshot captures it, and an [InspectionPriming] resource
 * is registered in `init`.
 */
class InspectionApiHandler internal constructor(
    private val chunks: ReferenceChunkPort,
    private val store: RepairStorePort,
    private val runner: LambdaInvokerPort,
    private val newInspectionId: () -> InspectionId = InspectionIdGenerator(),
) : RequestHandler<APIGatewayProxyRequestEvent, APIGatewayProxyResponseEvent> {

    /** Production constructor: one DynamoDB adapter pair and the async Lambda invoker. */
    constructor() : this(Wiring.fromEnvironment())

    private constructor(wiring: Wiring) : this(wiring.chunks, wiring.store, wiring.runner)

    init {
        // Real construction site: registering inside the Resource's own constructor would be inert.
        Core.getGlobalContext().register(InspectionPriming(HANDLER_NAME, ::warmUp))
    }

    /**
     * Warms the response serializer with a fixed empty sample. No store, Lambda, clock, randomness or caller
     * data is touched, so the snapshot holds scaffolding only.
     */
    private fun warmUp() {
        inspectionJson.encodeToString(InspectionStatusResponse(inspectionId = "", status = ""))
        InspectionResponses.error(HTTP_NOT_FOUND, NOT_FOUND_MESSAGE)
    }

    override fun handleRequest(
        input: APIGatewayProxyRequestEvent,
        context: Context,
    ): APIGatewayProxyResponseEvent {
        val requestId = UUID.randomUUID().toString()
        return runCatching { route(input, requestId) }
            .getOrElse { throwable ->
                // Type only: a throwable's message or stack can quote caller payload.
                logger.error {
                    "Unhandled fault handling inspection request requestId=$requestId " +
                        "exceptionType=${throwable.javaClass.name}"
                }
                InspectionResponses.error(HTTP_INTERNAL_ERROR, GENERIC_ERROR_MESSAGE)
            }
    }

    private fun route(input: APIGatewayProxyRequestEvent, requestId: String): APIGatewayProxyResponseEvent =
        when (input.httpMethod?.uppercase()) {
            "POST" -> create(input, requestId)
            "GET" -> read(input.pathParameters?.get(PATH_PARAMETER), requestId)
            else -> InspectionResponses.error(HTTP_NOT_FOUND, NOT_FOUND_MESSAGE)
        }

    private fun create(input: APIGatewayProxyRequestEvent, requestId: String): APIGatewayProxyResponseEvent {
        if (!isJsonMediaType(input.headers)) {
            logger.info { "Rejected unsupported media type requestId=$requestId" }
            return InspectionResponses.error(HTTP_UNSUPPORTED_MEDIA_TYPE, UNSUPPORTED_MEDIA_TYPE_MESSAGE)
        }
        val request = runCatching { inspectionJson.decodeFromString<InspectionRequest>(input.body.orEmpty()) }
            .getOrElse { parseError ->
                // Type only: a serialization error message can quote the malformed body.
                logger.info {
                    "Rejected malformed request body requestId=$requestId exceptionType=${parseError.javaClass.name}"
                }
                return InspectionResponses.error(HTTP_BAD_REQUEST, PARSE_ERROR_MESSAGE)
            }
        val valid = when (val result = InspectionRequestValidator.validate(request)) {
            is InspectionValidation.Invalid -> {
                logger.info { "Rejected invalid inspection request requestId=$requestId" }
                return InspectionResponses.error(HTTP_BAD_REQUEST, result.message)
            }
            is InspectionValidation.Valid -> result
        }

        val id = newInspectionId()
        val inspection = Inspection(
            id = id,
            question = valid.question.copy(examContext = null),
            examContext = valid.question.examContext,
            status = InspectionStatus.ACCEPTED,
        )
        runBlocking {
            // Persist first, then invoke: the runner reads the inspection from the store (Req 6.2).
            chunks.create(inspection, valid.chunks)
            runner.invokeRunner(id)
        }
        logger.info {
            "Accepted inspection inspectionId=${id.value} chunks=${valid.chunks.size} requestId=$requestId"
        }
        return InspectionResponses.json(
            HTTP_ACCEPTED,
            inspectionJson.encodeToString(InspectionAcceptedResponse(id.value, InspectionStatus.ACCEPTED.name)),
        )
    }

    private fun read(rawId: String?, requestId: String): APIGatewayProxyResponseEvent {
        // A malformed id cannot name an inspection: answer 404 without touching the store.
        if (rawId == null || !InspectionIdGenerator.FORMAT.matches(rawId)) {
            return InspectionResponses.error(HTTP_NOT_FOUND, NOT_FOUND_MESSAGE)
        }
        val id = InspectionId(rawId)
        val snapshot = runBlocking { store.snapshot(id) }
            ?: return InspectionResponses.error(HTTP_NOT_FOUND, NOT_FOUND_MESSAGE)
        logger.info {
            "Read inspection inspectionId=${id.value} status=${snapshot.status.name} requestId=$requestId"
        }
        return InspectionResponses.json(HTTP_OK, inspectionJson.encodeToString(statusBody(id, snapshot)))
    }

    private fun statusBody(id: InspectionId, snapshot: InspectionSnapshot): InspectionStatusResponse {
        val sessionId = snapshot.sessionId
        val stopReason = snapshot.stopReason?.name
        return when (snapshot.status) {
            InspectionStatus.COMPLETED -> InspectionStatusResponse(
                inspectionId = id.value,
                status = snapshot.status.name,
                report = snapshot.report,
                sessionId = sessionId,
                stopReason = stopReason,
            )
            InspectionStatus.FAILED -> InspectionStatusResponse(
                inspectionId = id.value,
                status = snapshot.status.name,
                failureReason = snapshot.failureReason?.name,
                sessionId = sessionId,
                stopReason = stopReason,
            )
            else -> InspectionStatusResponse(
                inspectionId = id.value,
                status = snapshot.status.name,
                sessionId = sessionId,
            )
        }
    }

    /** Reads `Content-Type` case-insensitively and compares the bare media type to `application/json`. */
    private fun isJsonMediaType(headers: Map<String, String>?): Boolean {
        val contentType = headers
            ?.entries
            ?.firstOrNull { it.key.equals(CONTENT_TYPE_HEADER, ignoreCase = true) }
            ?.value
            ?: return false
        return contentType.substringBefore(';').trim().lowercase() == JSON_MEDIA_TYPE
    }

    /** The production object graph, built once at construction. */
    private class Wiring(
        val chunks: ReferenceChunkPort,
        val store: RepairStorePort,
        val runner: LambdaInvokerPort,
    ) {
        companion object {
            const val RUNNER_FUNCTION_ENV_VAR = "RUNNER_FUNCTION_NAME"

            fun fromEnvironment(env: Map<String, String> = System.getenv()): Wiring {
                val config = InspectionStoreConfig.fromEnvironment(env)
                val dynamo = runBlocking { DynamoDbClient.fromEnvironment() }
                val lambda = runBlocking { LambdaClient.fromEnvironment() }
                val runnerName = requireNotNull(env[RUNNER_FUNCTION_ENV_VAR]) { "$RUNNER_FUNCTION_ENV_VAR is not set" }
                return Wiring(
                    chunks = DynamoReferenceChunkStore(dynamo, config),
                    store = DynamoRepairStore(dynamo, config),
                    runner = AwsLambdaInvoker(lambda, runnerName),
                )
            }
        }
    }

    private companion object {
        const val HANDLER_NAME = "InspectionApiHandler"
        const val HTTP_OK = 200
        const val HTTP_ACCEPTED = 202
        const val HTTP_BAD_REQUEST = 400
        const val HTTP_NOT_FOUND = 404
        const val HTTP_UNSUPPORTED_MEDIA_TYPE = 415
        const val HTTP_INTERNAL_ERROR = 500

        const val PATH_PARAMETER = "inspectionId"
        const val CONTENT_TYPE_HEADER = "Content-Type"
        const val JSON_MEDIA_TYPE = "application/json"

        const val PARSE_ERROR_MESSAGE = "The request body is not valid JSON."
        const val UNSUPPORTED_MEDIA_TYPE_MESSAGE = "The request must use Content-Type: application/json."
        const val NOT_FOUND_MESSAGE = "The inspection was not found."
        const val GENERIC_ERROR_MESSAGE = "The inspection request could not be completed."
    }
}

/** Builds JSON responses; the error envelope is the uniform `{"error": "<message>"}` shape. */
internal object InspectionResponses {
    fun json(status: Int, body: String): APIGatewayProxyResponseEvent =
        APIGatewayProxyResponseEvent()
            .withStatusCode(status)
            .withHeaders(mapOf("Content-Type" to "application/json"))
            .withBody(body)

    fun error(status: Int, message: String): APIGatewayProxyResponseEvent =
        json(status, inspectionJson.encodeToString(InspectionErrorResponse(message)))
}
