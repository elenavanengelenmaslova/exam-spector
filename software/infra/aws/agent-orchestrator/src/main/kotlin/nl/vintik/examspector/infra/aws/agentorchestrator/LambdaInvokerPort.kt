package nl.vintik.examspector.infra.aws.agentorchestrator

import aws.sdk.kotlin.services.lambda.LambdaClient
import aws.sdk.kotlin.services.lambda.invoke
import aws.sdk.kotlin.services.lambda.model.InvocationType
import nl.vintik.examspector.agent.application.port.InspectionId

/**
 * Starts the inspection runner for one inspection, asynchronously. Returning means the invocation was
 * accepted for queuing, not that the run finished (Req 9.1, 9.2).
 */
internal interface LambdaInvokerPort {
    suspend fun invokeRunner(inspectionId: InspectionId)
}

/**
 * [LambdaInvokerPort] over the Lambda `Invoke` API with `InvocationType=Event`. The payload carries only
 * the inspection id: the runner loads everything else from the store, so no question content travels in
 * the event. Automatic retries are disabled on the function itself (`EventInvokeConfig`,
 * `MaximumRetryAttempts: 0`), so a failed run is never silently re-run (Req 9.9, 9.10).
 */
internal class AwsLambdaInvoker(
    private val client: LambdaClient,
    private val functionName: String,
) : LambdaInvokerPort {

    init {
        require(functionName.isNotBlank()) { "functionName must not be blank" }
    }

    override suspend fun invokeRunner(inspectionId: InspectionId) {
        val response = client.invoke {
            functionName = this@AwsLambdaInvoker.functionName
            invocationType = InvocationType.Event
            payload = """{"inspectionId":"${inspectionId.value}"}""".encodeToByteArray()
        }
        check(response.statusCode == ACCEPTED) { "Async invoke was not accepted: status ${response.statusCode}" }
    }

    private companion object {
        const val ACCEPTED = 202
    }
}
