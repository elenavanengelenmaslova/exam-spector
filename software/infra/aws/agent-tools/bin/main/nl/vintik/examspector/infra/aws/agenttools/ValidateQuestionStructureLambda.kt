package nl.vintik.examspector.infra.aws.agenttools

import aws.sdk.kotlin.services.dynamodb.DynamoDbClient
import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestHandler
import kotlinx.coroutines.runBlocking
import nl.vintik.examspector.agent.application.port.OriginalQuestionPort
import nl.vintik.examspector.infra.aws.agentstore.DynamoOriginalQuestionStore
import nl.vintik.examspector.infra.aws.agentstore.InspectionStoreConfig
import nl.vintik.examspector.infra.aws.agenttools.runtime.ToolPriming
import nl.vintik.examspector.infra.aws.agenttools.tool.ValidateQuestionStructureHandler
import org.crac.Core

/**
 * Lambda entry point for the `validate_question_structure` Gateway target. The event is the tool
 * arguments map (see [nl.vintik.examspector.infra.aws.agenttools.tool.ToolHandler]).
 *
 * The DynamoDB client and the read-only original-question adapter are built at construction so the
 * SnapStart snapshot captures them; the CRaC resource is registered here, in `init`, so there is a real
 * construction site. Priming sends a malformed id, which is rejected before any store access.
 */
class ValidateQuestionStructureLambda internal constructor(originals: OriginalQuestionPort) :
    RequestHandler<Map<String, Any?>, Map<String, Any?>> {

    /** Production constructor: one DynamoDB client and the exact-key original-question adapter. */
    constructor() : this(createStore())

    private val handler = ValidateQuestionStructureHandler(originals)

    init {
        Core.getGlobalContext().register(ToolPriming("ValidateQuestionStructureLambda", ::warmUp))
    }

    /** Malformed on purpose: fails the id format check before any store access; no caller data. */
    private fun warmUp() {
        handler.handle(mapOf("inspectionId" to "warm-up"))
    }

    override fun handleRequest(input: Map<String, Any?>, context: Context): Map<String, Any?> =
        handler.handle(input)

    internal companion object {
        fun createStore(): OriginalQuestionPort {
            val config = InspectionStoreConfig.fromEnvironment()
            val client = runBlocking { DynamoDbClient.fromEnvironment() }
            return DynamoOriginalQuestionStore(client, config)
        }
    }
}
