package nl.vintik.examspector.infra.aws.agenttools

import com.amazonaws.services.lambda.runtime.Context
import com.amazonaws.services.lambda.runtime.RequestHandler
import nl.vintik.examspector.infra.aws.agenttools.runtime.ToolPriming
import nl.vintik.examspector.infra.aws.agenttools.tool.ValidateQuestionStructureHandler
import org.crac.Core

/**
 * Lambda entry point for the `validate_question_structure` Gateway target. The event is the tool
 * arguments map (see [nl.vintik.examspector.infra.aws.agenttools.tool.ToolHandler]).
 *
 * The CRaC resource is registered here, in `init`, so there is a real construction site.
 */
class ValidateQuestionStructureLambda : RequestHandler<Map<String, Any?>, Map<String, Any?>> {
    private val handler = ValidateQuestionStructureHandler()

    init {
        Core.getGlobalContext().register(ToolPriming("ValidateQuestionStructureLambda", ::warmUp))
    }

    /** Fixed synthetic question: warms serializers and the validator; no caller data. */
    private fun warmUp() {
        handler.handle(
            mapOf(
                "stem" to "warm-up",
                "format" to "MULTIPLE_CHOICE",
                "options" to listOf(
                    mapOf("id" to "A", "text" to "a", "isCorrect" to true),
                    mapOf("id" to "B", "text" to "b", "isCorrect" to false),
                ),
            ),
        )
    }

    override fun handleRequest(input: Map<String, Any?>, context: Context): Map<String, Any?> =
        handler.handle(input)
}
