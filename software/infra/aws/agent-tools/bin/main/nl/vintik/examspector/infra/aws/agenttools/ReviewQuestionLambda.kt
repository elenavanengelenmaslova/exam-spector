package nl.vintik.examspector.infra.aws.agenttools

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestHandler
import nl.vintik.examspector.agent.application.port.OriginalQuestionPort
import nl.vintik.examspector.application.usecase.ReviewQuestionUseCase
import nl.vintik.examspector.infra.aws.agenttools.runtime.ToolKoinBootstrap
import nl.vintik.examspector.infra.aws.agenttools.runtime.ToolPriming
import nl.vintik.examspector.infra.aws.agenttools.tool.ReviewQuestionHandler
import org.crac.Core

/**
 * Lambda entry point for the `review_question` Gateway target. The Koin graph and the read-only
 * original-question adapter resolve at construction so the SnapStart snapshot captures them; the CRaC
 * resource is registered in `init`.
 */
class ReviewQuestionLambda internal constructor(
    reviewQuestion: ReviewQuestionUseCase,
    originals: OriginalQuestionPort,
) : RequestHandler<Map<String, Any?>, Map<String, Any?>> {

    /** Production constructor: the inherited use case from Koin, and the exact-key store adapter. */
    constructor() : this(
        ToolKoinBootstrap.init().get<ReviewQuestionUseCase>(),
        ValidateQuestionStructureLambda.createStore(),
    )

    private val handler = ReviewQuestionHandler(reviewQuestion, originals)

    init {
        Core.getGlobalContext().register(ToolPriming("ReviewQuestionLambda", ::warmUp))
    }

    /**
     * Malformed on purpose: fails the id format check before any store access or model call, so priming
     * warms serializers and the handler without touching DynamoDB, Bedrock or caller data.
     */
    private fun warmUp() {
        handler.handle(mapOf("inspectionId" to "warm-up"))
    }

    override fun handleRequest(input: Map<String, Any?>, context: Context): Map<String, Any?> =
        handler.handle(input)
}
