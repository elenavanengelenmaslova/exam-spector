package nl.vintik.examspector.infra.aws.evalaws.inspection

import aws.smithy.kotlin.runtime.auth.awscredentials.Credentials
import aws.smithy.kotlin.runtime.auth.awssigning.AwsSigningConfig
import aws.smithy.kotlin.runtime.auth.awssigning.DefaultAwsSigner
import aws.smithy.kotlin.runtime.http.HttpBody
import aws.smithy.kotlin.runtime.http.HttpMethod
import aws.smithy.kotlin.runtime.http.request.HttpRequestBuilder
import aws.smithy.kotlin.runtime.http.request.url
import aws.smithy.kotlin.runtime.net.url.Url
import aws.smithy.kotlin.runtime.time.Instant

/**
 * Signs a [WireRequest] with Signature Version 4 for API Gateway `AWS_IAM` authorisation
 * (service name `execute-api`) using the SDK's own signer, so the signature is computed exactly the way the
 * AWS SDKs compute it. The payload hash is calculated from the body, so a tampered body invalidates it.
 *
 * [credentials] is resolved per request: the default credential chain refreshes expiring session credentials
 * itself. Nothing here logs, and no credential is stored beyond the call.
 */
internal class SigV4RequestSigner(
    private val region: String,
    private val credentials: suspend () -> Credentials,
    private val clock: () -> Instant = { Instant.now() },
    private val service: String = SERVICE,
) : RequestSigner {
    init {
        require(region.isNotBlank()) { "region must not be blank" }
    }

    override suspend fun sign(request: WireRequest): WireRequest {
        val builder = HttpRequestBuilder().apply {
            method = HttpMethod.parse(request.method)
            url(Url.parse(request.url))
            request.headers.forEach { (name, value) -> headers.append(name, value) }
            body = request.body?.let { HttpBody.fromBytes(it) } ?: HttpBody.Empty
        }
        val config = AwsSigningConfig {
            this.region = this@SigV4RequestSigner.region
            this.service = this@SigV4RequestSigner.service
            this.credentials = this@SigV4RequestSigner.credentials()
            this.signingDate = clock()
        }
        val signed = DefaultAwsSigner.sign(builder.build(), config).output
        val headers = LinkedHashMap<String, String>()
        signed.headers.entries().forEach { (name, values) -> headers[name] = values.joinToString(",") }
        return WireRequest(request.method, request.url, headers, request.body)
    }

    companion object {
        const val SERVICE = "execute-api"
    }
}
