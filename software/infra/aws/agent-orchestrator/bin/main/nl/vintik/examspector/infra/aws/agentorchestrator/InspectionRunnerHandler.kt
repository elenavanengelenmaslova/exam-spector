package nl.vintik.examspector.infra.aws.agentorchestrator

import aws.sdk.kotlin.services.bedrockagentcore.BedrockAgentCoreClient
import aws.sdk.kotlin.services.bedrockruntime.BedrockRuntimeClient
import aws.sdk.kotlin.services.dynamodb.DynamoDbClient
import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestHandler
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.runBlocking
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.infra.aws.agentstore.DynamoReferenceChunkStore
import nl.vintik.examspector.infra.aws.agentstore.DynamoRepairStore
import nl.vintik.examspector.infra.aws.agentstore.InspectionStoreConfig
import nl.vintik.examspector.infra.aws.core.config.KillSwitchGate
import org.crac.Core

private val logger = KotlinLogging.logger {}

/**
 * Async target of `POST /v1/inspections` (event `{"inspectionId": "..."}`, `InvocationType=Event`).
 *
 * Delegates to [InspectionRunner]; this class only validates the event, builds the production object graph
 * at construction (so a SnapStart snapshot captures it; CRaC priming is task 9.5) and never lets an
 * exception escape, because Lambda's automatic retries are disabled and a failed run is recorded `FAILED`
 * rather than re-run (Req 9.10). Logs carry the inspection id, status values and metrics only.
 */
class InspectionRunnerHandler internal constructor(
    private val runner: InspectionRunner,
) : RequestHandler<Map<String, Any?>, Map<String, Any?>> {

    /** Production constructor: DynamoDB store, harness adapter, inherited kill switch. */
    constructor() : this(buildRunner(System.getenv()))

    init {
        // Real construction site: registering inside the Resource's own constructor would be inert.
        Core.getGlobalContext().register(InspectionPriming(HANDLER_NAME, ::warmUp))
    }

    /**
     * Warms the event check and the fixed empty response with no inspection id. The runner, harness,
     * DynamoDB and Lambda are never called, and no clock, randomness or caller data is touched.
     */
    private fun warmUp() {
        handle(emptyMap())
    }

    override fun handleRequest(input: Map<String, Any?>, context: Context): Map<String, Any?> = handle(input)

    private fun handle(input: Map<String, Any?>): Map<String, Any?> {
        val raw = (input[EVENT_KEY] as? String)?.takeIf { InspectionIdGenerator.FORMAT.matches(it) }
        if (raw == null) {
            logger.warn { "Runner invoked with an invalid event" }
            return mapOf("handled" to false)
        }
        val outcome = runBlocking { runner.run(InspectionId(raw)) }
        return mapOf("handled" to true, "outcome" to outcome.name)
    }

    private companion object {
        const val HANDLER_NAME = "InspectionRunnerHandler"
        const val EVENT_KEY = "inspectionId"

        fun buildRunner(env: Map<String, String>): InspectionRunner {
            val config = HarnessConfig.fromEnvironment(env)
            val dynamo = runBlocking { DynamoDbClient.fromEnvironment() }
            val agentCore = runBlocking { BedrockAgentCoreClient.fromEnvironment() }
            val requests = AgentRequestBuilder(config)
            val budget = RepairBudgetConfig.fromEnvironment(env)
            val storeConfig = InspectionStoreConfig.fromEnvironment(env)
            val screening = ScreeningConfig.fromEnvironment(env)
            // Created only when screening is on, so OFF needs no Guardrail client or configuration.
            val guardrailClient by lazy { runBlocking { BedrockRuntimeClient.fromEnvironment() } }
            return InspectionRunner(
                store = DynamoRepairStore(dynamo, storeConfig),
                agent = HarnessAgentAdapter(agentCore, config, requests, budget),
                requests = requests,
                sessions = SessionIdGenerator(),
                budget = budget,
                chunkReader = DynamoReferenceChunkStore(dynamo, storeConfig),
                screeningMode = screening.mode,
                screeningFactory = { id -> BedrockGuardrailScreening(guardrailClient, screening, id.value) },
                aiReviewEnabled = KillSwitchGate::aiReviewEnabled,
            )
        }
    }
}
