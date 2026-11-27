package nl.vintik.examspector.infra.aws.evalaws.inspection

import aws.sdk.kotlin.runtime.auth.credentials.DefaultChainCredentialsProvider
import nl.vintik.examspector.eval.harness.InspectionClientPort
import nl.vintik.examspector.eval.harness.InspectionClientPortFactory

/**
 * ServiceLoader entry for the gated remote eval. Needs `EVAL_API_BASE_URL` (the deployed API origin plus
 * stage). Region is `AWS_REGION` / `AWS_DEFAULT_REGION`, default eu-west-1; credentials come from the
 * default chain, never from a file or variable this code reads itself.
 *
 * [create] makes no network call and resolves no credential: the chain is consulted on the first signed
 * request. A missing or non-https base URL throws [IllegalStateException] with a fixed message, so a run
 * that cannot reach the stack fails loudly before it submits anything.
 */
class SigV4InspectionClientPortFactory(
    private val env: Map<String, String> = System.getenv(),
) : InspectionClientPortFactory {
    override fun create(): InspectionClientPort {
        val baseUrl = env[BASE_URL_ENV]?.takeIf { it.isNotBlank() }
            ?: error("$BASE_URL_ENV is not set. Set it to the deployed API origin plus stage, e.g. https://<id>.execute-api.eu-west-1.amazonaws.com/prod. Nothing was called.")
        val region = env["AWS_REGION"]?.takeIf { it.isNotBlank() }
            ?: env["AWS_DEFAULT_REGION"]?.takeIf { it.isNotBlank() }
            ?: DEFAULT_REGION
        val provider = DefaultChainCredentialsProvider()
        val signer = SigV4RequestSigner(region, credentials = { provider.resolve() })
        return runCatching { SignedInspectionClient(baseUrl, signer, JdkHttpTransport()) }
            .getOrElse { error("$BASE_URL_ENV must be an https URL. Nothing was called.") }
    }

    companion object {
        const val BASE_URL_ENV = "EVAL_API_BASE_URL"
        const val DEFAULT_REGION = "eu-west-1"
    }
}
