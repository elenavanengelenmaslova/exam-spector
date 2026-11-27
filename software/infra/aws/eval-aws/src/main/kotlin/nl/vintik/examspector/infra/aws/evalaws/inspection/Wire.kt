package nl.vintik.examspector.infra.aws.evalaws.inspection

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.coroutines.future.await

/** A plain HTTP request. The seam between signing, transport and the client, so tests need no network. */
internal class WireRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val body: ByteArray?,
)

/** A plain HTTP response. [body] is held only to be parsed; it is never logged or put in an exception. */
internal class WireResponse(val status: Int, val body: String)

internal fun interface HttpTransport {
    suspend fun send(request: WireRequest): WireResponse
}

internal fun interface RequestSigner {
    suspend fun sign(request: WireRequest): WireRequest
}

/** Request headers the JDK client sets itself and refuses to accept from the caller. */
private val RESTRICTED_HEADERS = setOf("host", "content-length", "connection", "expect", "upgrade")

/**
 * [HttpTransport] over the JDK HTTP client (no extra dependency). Explicit connect and request timeouts so a
 * dead endpoint cannot hang a paid run. Redirects are never followed: a signed request must not be replayed
 * at another host.
 */
internal class JdkHttpTransport(
    connectTimeout: Duration = DEFAULT_CONNECT_TIMEOUT,
    private val requestTimeout: Duration = DEFAULT_REQUEST_TIMEOUT,
    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(connectTimeout)
        .followRedirects(HttpClient.Redirect.NEVER)
        .build(),
) : HttpTransport {
    override suspend fun send(request: WireRequest): WireResponse {
        val builder = HttpRequest.newBuilder(URI.create(request.url)).timeout(requestTimeout)
        request.headers.forEach { (name, value) ->
            if (name.lowercase() !in RESTRICTED_HEADERS) builder.header(name, value)
        }
        val publisher = request.body?.let { HttpRequest.BodyPublishers.ofByteArray(it) } ?: HttpRequest.BodyPublishers.noBody()
        builder.method(request.method, publisher)
        val response = client.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString()).await()
        return WireResponse(response.statusCode(), response.body().orEmpty())
    }

    companion object {
        val DEFAULT_CONNECT_TIMEOUT: Duration = Duration.ofSeconds(10)
        val DEFAULT_REQUEST_TIMEOUT: Duration = Duration.ofSeconds(30)
    }
}
