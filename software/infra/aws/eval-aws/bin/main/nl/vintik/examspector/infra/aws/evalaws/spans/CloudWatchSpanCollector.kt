package nl.vintik.examspector.infra.aws.evalaws.spans

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import nl.vintik.examspector.eval.harness.SpanCollectorPort
import java.time.Duration
import java.time.Instant

private val logger = KotlinLogging.logger {}

/**
 * [SpanCollectorPort] reading one session's OpenTelemetry spans from the AgentCore spans log group
 * (`aws/spans`, populated when CloudWatch Transaction Search is on) with a Logs Insights query filtered on the
 * session id attribute, ordered by time.
 *
 * Log group name follows the AgentCore evaluation diagnostic guidance (`aws/spans`). The filter uses the
 * attribute the managed harness actually emits, `session.id` (verified against live spans; see F-004).
 *
 * - The session id is interpolated into the query, so it must match a strict id shape; anything else returns no
 *   spans (a failure to collect, never a query built from unchecked text).
 * - Returns an empty list when telemetry is not ingested yet, which `SubmitAndCollect` retries and finally
 *   reports as `NO_SPANS`. A query that fails throws; the caller treats that as "no spans yet".
 * - Rows that are not JSON documents are skipped and counted, never invented.
 *
 * Content-free logging: counts and the session id only. Spans can carry question content, so they are returned
 * to the caller and never logged.
 */
internal class CloudWatchSpanCollector(
    private val insights: LogsInsightsQuery,
    private val logGroupName: String = DEFAULT_LOG_GROUP,
    private val lookback: Duration = DEFAULT_LOOKBACK,
    private val maxSpans: Int = DEFAULT_MAX_SPANS,
    private val clock: () -> Instant = Instant::now,
) : SpanCollectorPort {
    init {
        require(logGroupName.isNotBlank()) { "logGroupName must not be blank" }
        require(!lookback.isNegative && !lookback.isZero) { "lookback must be positive" }
        require(maxSpans in 1..MAX_INSIGHTS_LIMIT) { "maxSpans must be within 1..$MAX_INSIGHTS_LIMIT" }
    }

    override suspend fun spans(sessionId: String): List<JsonElement> {
        if (!SESSION_ID.matches(sessionId)) {
            logger.warn { "span collection skipped: session id has an unexpected shape" }
            return emptyList()
        }
        val end = clock()
        val rows = insights.run(logGroupName, end.minus(lookback).epochSecond, end.epochSecond, queryFor(sessionId))
        val spans = rows.mapNotNull { row -> row["@message"]?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() } }
        logger.info { "collected spans sessionId=$sessionId rows=${rows.size} spans=${spans.size} unparsable=${rows.size - spans.size}" }
        return spans
    }

    internal fun queryFor(sessionId: String): String =
        // The managed harness emits OpenTelemetry's `session.id`, not `session_id` (failure F-004: the old
        // filter returned 0 of the 26 spans of a live session). Backticks keep the dotted key one field.
        "fields @timestamp, @message | filter `attributes.session.id` = '$sessionId' | sort @timestamp asc | limit $maxSpans"

    companion object {
        const val DEFAULT_LOG_GROUP = "aws/spans"
        val DEFAULT_LOOKBACK: Duration = Duration.ofHours(3)
        const val DEFAULT_MAX_SPANS = 1_000
        /** CloudWatch Logs Insights accepts `limit` up to 10,000. */
        const val MAX_INSIGHTS_LIMIT = 10_000
        /** Matches the server-generated runtime session id (`insp-<hex>-<uuid>`) and any other plain id. */
        internal val SESSION_ID = Regex("^[A-Za-z0-9._-]{1,128}$")
    }
}
