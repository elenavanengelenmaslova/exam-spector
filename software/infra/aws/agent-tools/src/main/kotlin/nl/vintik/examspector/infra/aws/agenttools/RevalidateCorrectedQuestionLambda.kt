package nl.vintik.examspector.infra.aws.agenttools

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestHandler
import nl.vintik.examspector.application.usecase.ReviewQuestionUseCase
import nl.vintik.examspector.infra.aws.agenttools.runtime.ToolKoinBootstrap
import nl.vintik.examspector.infra.aws.agenttools.runtime.ToolPriming
import nl.vintik.examspector.infra.aws.agenttools.tool.RevalidateCorrectedQuestionHandler
import org.crac.Core

/**
 * Lambda entry point for the `revalidate_corrected_question` Gateway target. The Koin graph resolves at
 * construction so the SnapStart snapshot captures it; the CRaC resource is registered in `init`.
 */
class RevalidateCorrectedQuestionLambda internal constructor(reviewQuestion: ReviewQuestionUseCase) :
    RequestHandler<Map<String, Any?>, Map<String, Any?>> {

    /** Production constructor: resolves the inherited use case from the core/review Koin wiring. */
    constructor() : this(ToolKoinBootstrap.init().get<ReviewQuestionUseCase>())

    private val handler = RevalidateCorrectedQuestionHandler(reviewQuestion)

    init {
        Core.getGlobalContext().register(ToolPriming("RevalidateCorrectedQuestionLambda", ::warmUp))
    }

    /**
     * Fixed synthetic proposal with no correct option: it fails the structural check before any model
     * call, so priming warms serializers and validation without touching Bedrock or caller data.
     */
    private fun warmUp() {
        val option = { id: String ->
            mapOf("id" to id, "text" to "option $id", "isCorrect" to false, "explanation" to "warm-up")
        }
        handler.handle(
            mapOf(
                "question" to mapOf(
                    "stem" to "warm-up",
                    "format" to "MULTIPLE_CHOICE",
                    "options" to listOf(option("A"), option("B")),
                ),
            ),
        )
    }

    override fun handleRequest(input: Map<String, Any?>, context: Context): Map<String, Any?> =
        handler.handle(input)
}
