package nl.vintik.examspector.infra.aws.evalaws.spans

import aws.sdk.kotlin.services.cloudwatchlogs.CloudWatchLogsClient
import nl.vintik.examspector.eval.harness.SpanCollectorPort
import nl.vintik.examspector.eval.harness.SpanCollectorPortFactory
import java.time.Duration

/**
 * ServiceLoader entry for the gated remote eval. Region from `AWS_REGION` / `AWS_DEFAULT_REGION` (default
 * eu-west-1), credentials from the default chain. Optional `EVAL_SPANS_LOG_GROUP` (default `aws/spans`) and
 * `EVAL_SPANS_LOOKBACK_MINUTES` (default 180). Building the client makes no network call.
 */
class CloudWatchSpanCollectorPortFactory(
    private val env: Map<String, String> = System.getenv(),
) : SpanCollectorPortFactory {
    override fun create(): SpanCollectorPort {
        val region = env["AWS_REGION"]?.takeIf { it.isNotBlank() }
            ?: env["AWS_DEFAULT_REGION"]?.takeIf { it.isNotBlank() }
            ?: DEFAULT_REGION
        val lookback = env[LOOKBACK_ENV]?.trim()?.takeIf { it.isNotEmpty() }?.let {
            val minutes = it.toLongOrNull()?.takeIf { m -> m in 1..MAX_LOOKBACK_MINUTES }
                ?: error("$LOOKBACK_ENV must be an integer within 1..$MAX_LOOKBACK_MINUTES. Nothing was called.")
            Duration.ofMinutes(minutes)
        } ?: CloudWatchSpanCollector.DEFAULT_LOOKBACK
        val logGroup = env[LOG_GROUP_ENV]?.trim()?.takeIf { it.isNotEmpty() } ?: CloudWatchSpanCollector.DEFAULT_LOG_GROUP
        val client = CloudWatchLogsClient { this.region = region }
        return CloudWatchSpanCollector(CloudWatchLogsInsights(client), logGroup, lookback)
    }

    companion object {
        const val LOG_GROUP_ENV = "EVAL_SPANS_LOG_GROUP"
        const val LOOKBACK_ENV = "EVAL_SPANS_LOOKBACK_MINUTES"
        const val DEFAULT_REGION = "eu-west-1"
        private const val MAX_LOOKBACK_MINUTES = 7L * 24 * 60
    }
}
