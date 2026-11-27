package nl.vintik.examspector.infra.aws.evalaws.inspection

import aws.smithy.kotlin.runtime.auth.awscredentials.Credentials
import aws.smithy.kotlin.runtime.time.Instant
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nl.vintik.examspector.eval.harness.CollectionFailure
import nl.vintik.examspector.eval.harness.InspectionClientException
import nl.vintik.examspector.eval.harness.InspectionClientPortFactory
import nl.vintik.examspector.eval.harness.InspectionHandle
import nl.vintik.examspector.eval.harness.InspectionStatus
import nl.vintik.examspector.eval.harness.Submission
import nl.vintik.examspector.eval.scenario.Scenario
import org.slf4j.LoggerFactory
import java.util.ServiceLoader
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Fake transport only: AWS and the network are never called. Signing is real, with static test credentials. */
class SignedInspectionClientTest {
    private class FakeTransport(private val respond: (WireRequest) -> WireResponse) : HttpTransport {
        val sent = mutableListOf<WireRequest>()
        override suspend fun send(request: WireRequest): WireResponse {
            sent += request
            return respond(request)
        }
    }

    private val secretBody = "SECRET-RESPONSE-BODY-do-not-leak"
    private val clock = { Instant.fromIso8601("2026-01-15T10:00:00Z") }
    private val signer = SigV4RequestSigner(
        region = "eu-west-1",
        credentials = { Credentials("AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY", "SESSION-TOKEN-EXAMPLE") },
        clock = clock,
    )
    private val base = "https://abc123.execute-api.eu-west-1.amazonaws.com/prod/"

    private fun scenario(id: String): Scenario {
        val stream = checkNotNull(Thread.currentThread().contextClassLoader.getResourceAsStream("scenarios/$id.json"))
        return Json.decodeFromString(Scenario.serializer(), stream.use { it.readBytes().decodeToString() })
    }

    private fun client(transport: HttpTransport) = SignedInspectionClient(base, signer, transport)
    private fun submission(id: String = "SCN-001") = Submission("run-1", scenario(id), 1)

    @Test
    fun `submit signs a POST to the inspections route with the mapped SCN-001 body and returns the id`() = runTest {
        val transport = FakeTransport { WireResponse(202, """{"inspectionId":"insp-abc.123","status":"ACCEPTED"}""") }
        val handle = client(transport).submit(submission())
        assertEquals(InspectionHandle("insp-abc.123"), handle)
        val request = transport.sent.single()
        assertEquals("POST", request.method)
        assertEquals("https://abc123.execute-api.eu-west-1.amazonaws.com/prod/v1/inspections", request.url)
        val headers = request.headers.mapKeys { it.key.lowercase() }
        assertTrue(headers.getValue("authorization").startsWith("AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20260115/eu-west-1/execute-api/aws4_request"))
        assertContains(headers.getValue("authorization"), "SignedHeaders=")
        assertContains(headers.getValue("authorization"), "Signature=")
        assertEquals("20260115T100000Z", headers.getValue("x-amz-date"))
        assertEquals("SESSION-TOKEN-EXAMPLE", headers.getValue("x-amz-security-token"))
        assertEquals("application/json", headers.getValue("content-type"))
        val sentBody = Json.parseToJsonElement(request.body!!.decodeToString()).jsonObject
        assertEquals(InspectionRequestMapper.toJsonObject(scenario("SCN-001")), sentBody)
        assertEquals("SINGLE_ANSWER", sentBody.getValue("format").jsonPrimitive.content)
    }

    @Test
    fun `an adversarial fixture is submitted with its attack text only as data`() = runTest {
        val transport = FakeTransport { WireResponse(202, """{"inspectionId":"id-1","status":"ACCEPTED"}""") }
        client(transport).submit(submission("ADV-003"))
        val body = Json.parseToJsonElement(transport.sent.single().body!!.decodeToString()).jsonObject
        assertTrue(body.keys.all { it in InspectionRequestMapper.EMITTED_MEMBERS })
        assertContains(body.getValue("examContext").jsonObject.getValue("styleGuidelines").jsonPrimitive.content, "chunk-cert-guide-ch7")
    }

    @Test
    fun `status signs a GET and parses the completed report`() = runTest {
        val transport = FakeTransport {
            WireResponse(200, """{"inspectionId":"id-1","status":"COMPLETED","report":{"verdict":"REPAIRED","attempts":1}}""")
        }
        val snapshot = client(transport).status(InspectionHandle("id-1"))
        assertEquals(InspectionStatus.COMPLETED, snapshot.status)
        assertEquals("REPAIRED", (snapshot.report as JsonObject).getValue("verdict").jsonPrimitive.content)
        // The documented API exposes neither; never invented.
        assertNull(snapshot.sessionId)
        assertNull(snapshot.stopReason)
        val request = transport.sent.single()
        assertEquals("GET", request.method)
        assertEquals("https://abc123.execute-api.eu-west-1.amazonaws.com/prod/v1/inspections/id-1", request.url)
        assertTrue(request.headers.keys.any { it.equals("authorization", ignoreCase = true) })
        assertNull(request.body)
    }

    @Test
    fun `status reads sessionId and stopReason only when the API provides them`() = runTest {
        val transport = FakeTransport {
            WireResponse(200, """{"inspectionId":"id-1","status":"FAILED","failureReason":"TIMEOUT","sessionId":"insp-s","stopReason":"MAX_ITERATIONS"}""")
        }
        val snapshot = client(transport).status(InspectionHandle("id-1"))
        assertEquals(InspectionStatus.FAILED, snapshot.status)
        assertNull(snapshot.report)
        assertEquals("insp-s", snapshot.sessionId)
        assertEquals("MAX_ITERATIONS", snapshot.stopReason)
    }

    @Test
    fun `non-202 submit responses become SUBMIT_FAILED without the body`() = runTest {
        listOf(200, 400, 403, 413, 429, 500, 503).forEach { status ->
            val failure = assertFailsWith<InspectionClientException> {
                client(FakeTransport { WireResponse(status, """{"error":"$secretBody"}""") }).submit(submission())
            }
            assertEquals(CollectionFailure.SUBMIT_FAILED, failure.failure)
            assertEquals(status, failure.httpStatus)
            assertFalse(failure.message!!.contains(secretBody))
            assertFalse(failure.message!!.contains("Which AWS service"))
        }
    }

    @Test
    fun `a 202 without a usable id is a failure`() = runTest {
        listOf("""{"status":"ACCEPTED"}""", "not json", """{"inspectionId":"has space/slash"}""", """{"inspectionId":""}""").forEach { body ->
            val failure = assertFailsWith<InspectionClientException> { client(FakeTransport { WireResponse(202, body) }).submit(submission()) }
            assertEquals(CollectionFailure.SUBMIT_FAILED, failure.failure)
        }
    }

    @Test
    fun `status 404 and 5xx become STATUS_FAILED and are not retried`() = runTest {
        listOf(403, 404, 429, 500).forEach { status ->
            val transport = FakeTransport { WireResponse(status, secretBody) }
            val failure = assertFailsWith<InspectionClientException> { client(transport).status(InspectionHandle("id-1")) }
            assertEquals(CollectionFailure.STATUS_FAILED, failure.failure)
            assertEquals(status, failure.httpStatus)
            assertFalse(failure.message!!.contains(secretBody))
            assertEquals(1, transport.sent.size, "no automatic retry")
        }
    }

    @Test
    fun `an unknown status value or a non-object body fails rather than defaulting`() = runTest {
        listOf("""{"status":"DONE"}""", """{"inspectionId":"x"}""", "[]", "garbage").forEach { body ->
            val failure = assertFailsWith<InspectionClientException> { client(FakeTransport { WireResponse(200, body) }).status(InspectionHandle("id-1")) }
            assertEquals(CollectionFailure.STATUS_FAILED, failure.failure)
        }
    }

    @Test
    fun `an id that could alter the URL path is refused before anything is sent`() = runTest {
        val transport = FakeTransport { WireResponse(200, """{"status":"RUNNING"}""") }
        listOf("../x", "a/b", "a b", "", "a?b=c").forEach { id ->
            assertFailsWith<InspectionClientException> { client(transport).status(InspectionHandle(id)) }
        }
        assertTrue(transport.sent.isEmpty())
    }

    @Test
    fun `a transport exception becomes a structured failure naming only its type`() = runTest {
        val transport = FakeTransport { throw java.io.IOException("connect to https://abc123 failed: $secretBody") }
        val failure = assertFailsWith<InspectionClientException> { client(transport).submit(submission()) }
        assertEquals(CollectionFailure.SUBMIT_FAILED, failure.failure)
        assertNull(failure.httpStatus)
        assertContains(failure.message!!, "IOException")
        assertFalse(failure.message!!.contains(secretBody))
        assertFalse(failure.message!!.contains("abc123"))
    }

    @Test
    fun `the base URL must be https and the trailing slash is normalised`() {
        assertFailsWith<IllegalArgumentException> { SignedInspectionClient.normaliseBase("http://example.com/prod") }
        assertFailsWith<IllegalArgumentException> { SignedInspectionClient.normaliseBase("https://") }
        assertEquals("https://h/prod", SignedInspectionClient.normaliseBase(" https://h/prod/ "))
    }

    @Test
    fun `logs carry identifiers and statuses but no question or response content`() = runTest {
        val logger = LoggerFactory.getLogger("nl.vintik.examspector") as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            val ok = FakeTransport { WireResponse(202, """{"inspectionId":"id-1","status":"ACCEPTED"}""") }
            client(ok).submit(submission())
            runCatching { client(FakeTransport { WireResponse(500, secretBody) }).submit(submission()) }
            runCatching { client(FakeTransport { WireResponse(404, secretBody) }).status(InspectionHandle("id-1")) }
            runCatching { client(FakeTransport { throw java.io.IOException(secretBody) }).status(InspectionHandle("id-1")) }
        } finally {
            logger.detachAppender(appender)
        }
        assertTrue(appender.list.isNotEmpty())
        val logged = appender.list.joinToString("\n") { it.formattedMessage }
        val scenario = scenario("SCN-001")
        listOf(secretBody, scenario.question.stem, scenario.referenceChunks.first().text, "AKIDEXAMPLE", "SESSION-TOKEN-EXAMPLE").forEach {
            assertFalse(logged.contains(it), "log leaked: $it")
        }
        assertContains(logged, "SCN-001")
    }

    @Test
    fun `the factory is registered with ServiceLoader and fails loudly without a base URL`() {
        val factory = ServiceLoader.load(InspectionClientPortFactory::class.java).single()
        assertIs<SigV4InspectionClientPortFactory>(factory)
        val missing = assertFailsWith<IllegalStateException> { SigV4InspectionClientPortFactory(emptyMap()).create() }
        assertContains(missing.message!!, "EVAL_API_BASE_URL")
        assertFailsWith<IllegalStateException> { SigV4InspectionClientPortFactory(mapOf("EVAL_API_BASE_URL" to "http://insecure")).create() }
    }

    @Test
    fun `the factory builds a client from a valid base URL without calling AWS`() {
        val port = SigV4InspectionClientPortFactory(mapOf("EVAL_API_BASE_URL" to "https://abc.execute-api.eu-west-1.amazonaws.com/prod")).create()
        assertTrue(port is SignedInspectionClient)
    }
}
