package nl.vintik.examspector.infra.aws.agentevaluators.lambda

import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.CodeEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationLevel

/** A fixed synthetic request at the evaluator's first supported level. Carries no caller content. */
internal object PrimingRequest {
    fun forEvaluator(evaluator: CodeEvaluator): String {
        val level = evaluator.supportedLevels.minOrNull() ?: EvaluationLevel.SESSION
        val target = if (level == EvaluationLevel.SESSION) "null" else """{"traceIds":["warm-up"],"spanIds":["warm-up-tool"]}"""
        return """
            {"schemaVersion":"1.0","evaluatorId":"warm-up","evaluatorName":"warm-up","evaluationLevel":"$level",
             "evaluationInput":{"sessionSpans":[
               {"traceId":"warm-up","spanId":"warm-up-agent","name":"invoke_agent warm-up",
                "attributes":{"gen_ai.operation.name":"invoke_agent"}},
               {"traceId":"warm-up","spanId":"warm-up-tool","name":"execute_tool review_question",
                "startTimeUnixNano":1,"attributes":{"gen_ai.operation.name":"execute_tool",
                "gen_ai.tool.name":"review___review_question","gen_ai.tool.status":"success"}}]},
             "evaluationReferenceInputs":[],"evaluationTarget":$target}
        """.trimIndent()
    }
}
