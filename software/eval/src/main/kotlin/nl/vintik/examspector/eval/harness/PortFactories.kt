package nl.vintik.examspector.eval.harness

/**
 * ServiceLoader hooks so a gated remote eval can obtain the real [InspectionClientPort] and
 * [SpanCollectorPort] without a compile-time AWS dependency in this module. The real adapters live under
 * software/infra/aws (eval-aws), are on the test runtime classpath only, and are created only after the
 * caller is past its env gate.
 *
 * Unlike the store-snapshot factory, [create] MAY throw [IllegalStateException] with a fixed, content-free
 * message when required configuration (e.g. `EVAL_API_BASE_URL`) is missing: a remote run that cannot reach
 * the deployed stack must fail loudly rather than degrade. Creating a port never calls AWS.
 */
interface InspectionClientPortFactory {
    fun create(): InspectionClientPort
}

interface SpanCollectorPortFactory {
    fun create(): SpanCollectorPort
}

/**
 * A run that could not be collected, carrying the structured [failure] and, for an HTTP error, the status
 * code. The message is fixed text: it never contains a response body, a request body or any question content.
 */
class InspectionClientException(
    val failure: CollectionFailure,
    val httpStatus: Int? = null,
    message: String,
) : RuntimeException(message)
