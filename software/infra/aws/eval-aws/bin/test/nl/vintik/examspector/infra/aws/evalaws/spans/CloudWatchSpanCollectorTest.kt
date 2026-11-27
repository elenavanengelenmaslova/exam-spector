package nl.vintik.examspector.infra.aws.evalaws.spans

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import nl.vintik.examspector.eval.harness.SpanCollectorPortFactory
import org.slf4j.LoggerFactory
import java.time.Duration
import java.time.Instant
import java.util.ServiceLoader
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Fake Logs Insights only: AWS is never called. */
class CloudWatchSpanCollectorTest {
    private class FakeInsights(var rows: List<Map<String, String>> = emptyList(), var failure: Exception? = null) : LogsInsightsQuery {
        class Call(val group: String, val start: Long, val end: Long, val query: String)
        val calls = mutableListOf<Call>()
        override suspend fun run(logGroupName: String, startEpochSeconds: Long, endEpochSeconds: Long, query: String): List<Map<String, String>> {
            calls += Call(logGroupName, startEpochSeconds, endEpochSeconds, query)
            failure?.let { throw it }
            return rows
        }
    }

    private val now = Instant.parse("2026-01-15T10:00:00Z")
    private val session = "insp-0123456789abcdef0123456789abcdef-11111111-2222-3333-4444-555555555555"

    @Test
    fun `queries the aws spans log group for the session over the lookback window and parses each message`() = runTest {
        val insights = FakeInsights(
            listOf(
                mapOf("@timestamp" to "t1", "@message" to """{"traceId":"t","spanId":"s1","attributes":{"session.id":"x"}}"""),
                mapOf("@timestamp" to "t2", "@message" to """{"traceId":"t","spanId":"s2"}"""),
            ),
        )
        val spans = CloudWatchSpanCollector(insights, lookback = Duration.ofHours(2), clock = { now }).spans(session)
        assertEquals(listOf("s1", "s2"), spans.map { it.jsonObject.getValue("spanId").jsonPrimitive.content })
        val call = insights.calls.single()
        assertEquals("aws/spans", call.group)
        assertEquals(now.epochSecond, call.end)
        assertEquals(now.epochSecond - 7200, call.start)
        // F-004: the harness emits `session.id`; `session_id` matched none of a live session's spans.
        assertContains(call.query, "filter `attributes.session.id` = '$session'")
        assertFalse("session_id" in call.query)
        assertContains(call.query, "sort @timestamp asc")
        assertContains(call.query, "limit 1000")
    }

    @Test
    fun `no rows means no spans yet, not an error`() = runTest {
        assertTrue(CloudWatchSpanCollector(FakeInsights(), clock = { now }).spans(session).isEmpty())
    }

    @Test
    fun `rows that are not JSON documents are skipped and never invented`() = runTest {
        val insights = FakeInsights(listOf(mapOf("@message" to "not json"), mapOf("@timestamp" to "t"), mapOf("@message" to """{"spanId":"ok"}""")))
        assertEquals(1, CloudWatchSpanCollector(insights, clock = { now }).spans(session).size)
    }

    @Test
    fun `a session id that could alter the query is refused without running a query`() = runTest {
        val insights = FakeInsights()
        val collector = CloudWatchSpanCollector(insights, clock = { now })
        listOf("x' | stats count(*) by @log", "a b", "", "a\"b", "x".repeat(129)).forEach { assertTrue(collector.spans(it).isEmpty()) }
        assertTrue(insights.calls.isEmpty())
    }

    @Test
    fun `a failed query surfaces as an exception so the caller can retry later`() = runTest {
        val insights = FakeInsights(failure = IllegalStateException("the query ended as Failed"))
        assertFailsWith<IllegalStateException> { CloudWatchSpanCollector(insights, clock = { now }).spans(session) }
    }

    @Test
    fun `logs carry counts and the session id but never span content`() = runTest {
        val logger = LoggerFactory.getLogger("nl.vintik.examspector") as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            val insights = FakeInsights(listOf(mapOf("@message" to """{"spanId":"s","body":"SECRET-QUESTION-STEM"}""")))
            CloudWatchSpanCollector(insights, clock = { now }).spans(session)
        } finally {
            logger.detachAppender(appender)
        }
        val logged = appender.list.joinToString("\n") { it.formattedMessage }
        assertContains(logged, "spans=1")
        assertFalse(logged.contains("SECRET-QUESTION-STEM"))
    }

    @Test
    fun `invalid construction is rejected`() {
        assertFailsWith<IllegalArgumentException> { CloudWatchSpanCollector(FakeInsights(), lookback = Duration.ZERO) }
        assertFailsWith<IllegalArgumentException> { CloudWatchSpanCollector(FakeInsights(), maxSpans = 0) }
        assertFailsWith<IllegalArgumentException> { CloudWatchSpanCollector(FakeInsights(), logGroupName = " ") }
    }

    @Test
    fun `the factory is registered with ServiceLoader and rejects a bad lookback`() {
        assertIs<CloudWatchSpanCollectorPortFactory>(ServiceLoader.load(SpanCollectorPortFactory::class.java).single())
        assertFailsWith<IllegalStateException> { CloudWatchSpanCollectorPortFactory(mapOf("EVAL_SPANS_LOOKBACK_MINUTES" to "abc")).create() }
        assertFailsWith<IllegalStateException> { CloudWatchSpanCollectorPortFactory(mapOf("EVAL_SPANS_LOOKBACK_MINUTES" to "0")).create() }
    }
}
