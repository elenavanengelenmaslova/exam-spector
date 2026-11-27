package nl.vintik.examspector.infra.aws.evalaws.spans

import aws.sdk.kotlin.services.cloudwatchlogs.CloudWatchLogsClient
import aws.sdk.kotlin.services.cloudwatchlogs.model.GetQueryResultsRequest
import aws.sdk.kotlin.services.cloudwatchlogs.model.StartQueryRequest
import kotlinx.coroutines.delay

/** One CloudWatch Logs Insights query, run to completion. The seam that lets the collector be tested with a fake. */
internal fun interface LogsInsightsQuery {
    /** Rows as field-name to value maps. Throws on a failed, cancelled or timed-out query. */
    suspend fun run(logGroupName: String, startEpochSeconds: Long, endEpochSeconds: Long, query: String): List<Map<String, String>>
}

/**
 * [LogsInsightsQuery] over `StartQuery` / `GetQueryResults` (read-only, per the AgentCore diagnostic guidance:
 * `logs:StartQuery` and `logs:GetQueryResults`). Polls with a bounded attempt count; a query that does not
 * finish is a failure, never an empty success. No query text or result is logged.
 */
internal class CloudWatchLogsInsights(
    private val client: CloudWatchLogsClient,
    private val maxPolls: Int = 30,
    private val pollIntervalMillis: Long = 2_000,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) : LogsInsightsQuery {
    init {
        require(maxPolls >= 1) { "maxPolls must be at least 1" }
    }

    override suspend fun run(logGroupName: String, startEpochSeconds: Long, endEpochSeconds: Long, query: String): List<Map<String, String>> {
        val queryId = client.startQuery(
            StartQueryRequest {
                this.logGroupName = logGroupName
                this.startTime = startEpochSeconds
                this.endTime = endEpochSeconds
                this.queryString = query
            },
        ).queryId ?: error("the query returned no id")
        repeat(maxPolls) { attempt ->
            val response = client.getQueryResults(GetQueryResultsRequest { this.queryId = queryId })
            when (val state = response.status?.value) {
                "Complete" -> return response.results.orEmpty().map { row ->
                    row.mapNotNull { field -> field.field?.let { name -> name to field.value.orEmpty() } }.toMap()
                }
                "Failed", "Cancelled", "Timeout" -> error("the query ended as $state")
                else -> if (attempt < maxPolls - 1) pause(pollIntervalMillis)
            }
        }
        error("the query did not complete within $maxPolls polls")
    }
}
