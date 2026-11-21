package nl.vintik.examspector.infra.aws.agenttools

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestHandler
import nl.vintik.examspector.application.usecase.ReviewQuestionUseCase
import nl.vintik.examspector.infra.aws.agenttools.runtime.ToolKoinBootstrap
import nl.vintik.examspector.infra.aws.agenttools.runtime.ToolPriming
import nl.vintik.examspector.infra.aws.agenttools.tool.ReviewQuestionHandler
import org.crac.Core

/**
 * Lambda entry point for the `review_question` Gateway target. The Koin graph resolves at construction
 * so the SnapStart snapshot captures it; the CRaC resource is registered in `init`.
 */
class ReviewQuestionLambda internal constructor(reviewQuestion: ReviewQuestionUseCase) :
    RequestHandler<Map<String, Any?>, Map<String, Any?>> {

    /** Production constructor: resolves the inherited use case from the core/review Koin wiring. */
    constructor() : this(ToolKoinBootstrap.init().get<ReviewQuestionUseCase>())

    private val handler = ReviewQuestionHandler(reviewQuestion)

    init {
        Core.getGlobalContext().register(ToolPriming("ReviewQuestionLambda", ::warmUp))
    }

    /**
     * Fixed synthetic, structurally invalid question: the inherited use case rejects it before any
     * model call, so priming warms serializers and the use case without touching Bedrock or caller data.
     */
    private fun warmUp() {
        handler.handle(mapOf("stem" to "", "format" to "MULTIPLE_CHOICE", "options" to emptyList<Any?>()))
    }

    override fun handleRequest(input: Map<String, Any?>, context: Context): Map<String, Any?> =
        handler.handle(input)
}
