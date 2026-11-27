package nl.vintik.examspector.infra.aws.evalaws.inspection

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import nl.vintik.examspector.eval.harness.CollectionFailure
import nl.vintik.examspector.eval.harness.InspectionClientException
import nl.vintik.examspector.eval.harness.InspectionClientPort
import nl.vintik.examspector.eval.harness.InspectionHandle
import nl.vintik.examspector.eval.harness.InspectionSnapshot
import nl.vintik.examspector.eval.harness.InspectionStatus
import nl.vintik.examspector.eval.harness.Submission

private val logger = KotlinLogging.logger {}

/**
 * [InspectionClientPort] over the deployed REST API (`AWS_IAM`, SigV4, service `execute-api`):
 * `POST {base}/v1/inspections` (expects 202 + `inspectionId`) and `GET {base}/v1/inspections/{id}`
 * (expects 200 + `status`, and `report` once completed).
 *
 * - The request body is built by [InspectionRequestMapper] and carries no server-owned field.
 * - Every failure is an [InspectionClientException] with a fixed message and the HTTP status only; a response
 *   body, request body or question content never reaches an exception or a log line. A failure is never
 *   success: an unexpected status, an unparsable body or an unknown status value all fail.
 * - No automatic retry: a re-sent POST would start a second paid inspection. The caller's poll loop is the
 *   only repetition, and it only repeats the idempotent GET.
 * - `sessionId` and `stopReason` are optional status-body fields (docs/api/openapi.yaml). They are absent on
 *   older records and before the run starts, in which case they come back null.
 *
 * Logging is content-free: scenario id, repeat, inspection id, HTTP status and failure kind only.
 */
internal class SignedInspectionClient(
    baseUrl: String,
    private val signer: RequestSigner,
    private val transport: HttpTransport,
) : InspectionClientPort {
    private val base: String = normaliseBase(baseUrl)

    override suspend fun submit(submission: Submission): InspectionHandle {
        val body = InspectionRequestMapper.toJson(submission.scenario).encodeToByteArray()
        val request = WireRequest(
            method = "POST",
            url = "$base/v1/inspections",
            headers = mapOf("Content-Type" to "application/json", "Accept" to "application/json"),
            body = body,
        )
        val response = exchange(request, CollectionFailure.SUBMIT_FAILED)
        if (response.status != HTTP_ACCEPTED) {
            logger.warn { "submit rejected scenario=${submission.scenarioId} repeat=${submission.repeat} httpStatus=${response.status}" }
            throw InspectionClientException(CollectionFailure.SUBMIT_FAILED, response.status, "inspection was not accepted (HTTP ${response.status})")
        }
        val id = parseObject(response.body)?.string("inspectionId")?.takeIf { INSPECTION_ID.matches(it) }
            ?: throw InspectionClientException(CollectionFailure.SUBMIT_FAILED, response.status, "accepted response carried no usable inspection id")
        logger.info { "submitted scenario=${submission.scenarioId} repeat=${submission.repeat} inspectionId=$id" }
        return InspectionHandle(id)
    }

    override suspend fun status(handle: InspectionHandle): InspectionSnapshot {
        // The id is server-generated, but it goes into a signed URL path: refuse anything that is not id-shaped.
        if (!INSPECTION_ID.matches(handle.inspectionId)) {
            throw InspectionClientException(CollectionFailure.STATUS_FAILED, null, "inspection id has an unexpected shape")
        }
        val request = WireRequest(
            method = "GET",
            url = "$base/v1/inspections/${handle.inspectionId}",
            headers = mapOf("Accept" to "application/json"),
            body = null,
        )
        val response = exchange(request, CollectionFailure.STATUS_FAILED)
        if (response.status != HTTP_OK) {
            logger.warn { "status rejected inspectionId=${handle.inspectionId} httpStatus=${response.status}" }
            throw InspectionClientException(CollectionFailure.STATUS_FAILED, response.status, "status request failed (HTTP ${response.status})")
        }
        val json = parseObject(response.body)
            ?: throw InspectionClientException(CollectionFailure.STATUS_FAILED, response.status, "status response was not a JSON object")
        val status = json.string("status")?.let { name -> InspectionStatus.entries.firstOrNull { it.name == name } }
            ?: throw InspectionClientException(CollectionFailure.STATUS_FAILED, response.status, "status response carried an unknown status")
        val report = (json["report"] as? JsonObject)
        logger.debug { "status inspectionId=${handle.inspectionId} status=$status" }
        return InspectionSnapshot(
            status = status,
            report = report,
            sessionId = json.string("sessionId"),
            stopReason = json.string("stopReason"),
        )
    }

    private suspend fun exchange(request: WireRequest, failure: CollectionFailure): WireResponse =
        try {
            transport.send(signer.sign(request))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // The exception class only: a message from the HTTP stack can quote the URL or the request.
            logger.warn { "transport failure kind=$failure exceptionType=${error.javaClass.simpleName}" }
            throw InspectionClientException(failure, null, "request could not be completed (${error.javaClass.simpleName})")
        }

    private fun parseObject(body: String): JsonObject? =
        runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject

    private fun JsonObject.string(name: String): String? {
        val element: JsonElement = this[name] ?: return null
        if (element is JsonNull) return null
        return (element as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    companion object {
        private const val HTTP_OK = 200
        private const val HTTP_ACCEPTED = 202
        private val INSPECTION_ID = Regex("^[A-Za-z0-9._-]{1,128}$")

        /** Base URL = API origin + stage, e.g. `https://abc.execute-api.eu-west-1.amazonaws.com/prod`. HTTPS only. */
        fun normaliseBase(baseUrl: String): String {
            val trimmed = baseUrl.trim().trimEnd('/')
            require(trimmed.startsWith("https://")) { "the API base URL must be an https URL" }
            require(trimmed.length > "https://".length) { "the API base URL has no host" }
            return trimmed
        }
    }
}
