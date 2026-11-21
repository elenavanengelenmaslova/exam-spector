package nl.vintik.examspector.infra.aws.agenttools

import aws.sdk.kotlin.services.dynamodb.DynamoDbClient
import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestHandler
import kotlinx.coroutines.runBlocking
import nl.vintik.examspector.agent.application.port.ReferenceChunkPort
import nl.vintik.examspector.infra.aws.agentstore.DynamoReferenceChunkStore
import nl.vintik.examspector.infra.aws.agentstore.InspectionStoreConfig
import nl.vintik.examspector.infra.aws.agenttools.runtime.ToolPriming
import nl.vintik.examspector.infra.aws.agenttools.tool.FetchReferenceChunkHandler
import org.crac.Core

/**
 * Lambda entry point for the `fetch_reference_chunk` Gateway target. The DynamoDB client and adapter are
 * built at construction so the SnapStart snapshot captures them; the CRaC resource is registered in `init`.
 * Priming sends an argument-less event, which fails decoding before any store access, so it touches
 * neither the table nor any caller data.
 */
class FetchReferenceChunkLambda internal constructor(chunks: ReferenceChunkPort) :
    RequestHandler<Map<String, Any?>, Map<String, Any?>> {

    /** Production constructor: one DynamoDB client and the exact-key reference chunk adapter. */
    constructor() : this(createStore())

    private val handler = FetchReferenceChunkHandler(chunks)

    init {
        Core.getGlobalContext().register(ToolPriming("FetchReferenceChunkLambda", ::warmUp))
    }

    /** Malformed on purpose: fails argument decoding before any store access. */
    private fun warmUp() {
        handler.handle(mapOf("inspectionId" to "warm-up"))
    }

    override fun handleRequest(input: Map<String, Any?>, context: Context): Map<String, Any?> =
        handler.handle(input)

    private companion object {
        fun createStore(): ReferenceChunkPort {
            val config = InspectionStoreConfig.fromEnvironment()
            val client = runBlocking { DynamoDbClient.fromEnvironment() }
            return DynamoReferenceChunkStore(client, config)
        }
    }
}
