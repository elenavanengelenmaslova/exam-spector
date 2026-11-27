package nl.vintik.examspector.infra.aws.agentevaluators

/**
 * Fixture spans in the documented Strands/GenAI layout (`gen_ai.operation.name`, `gen_ai.tool.name`,
 * `gen_ai.tool.status`). Modelled on the AgentCore docs, NOT captured from a deployed harness: the
 * first real run must confirm the harness emits this shape. Shared by every evaluator test.
 */
object SpanFixtures {

    const val REVIEW_TOOL = "review___review_question"
    const val FETCH_TOOL = "fetch___fetch_reference_chunk"
    const val REVALIDATE_TOOL = "revalidate-corrected-question___revalidate_corrected_question"

    fun invokeAgent(traceId: String = "t1", spanId: String = "a1") = """
        {"traceId":"$traceId","spanId":"$spanId","name":"invoke_agent ExamSpector","scope":{"name":"strands.telemetry.tracer"},
         "startTimeUnixNano":100,"endTimeUnixNano":9000,"status":{"code":"OK"},
         "attributes":{"gen_ai.operation.name":"invoke_agent","session.id":"s1"}}
    """.trimIndent()

    /** An `invoke_agent` span carrying the agent's final response text as a `gen_ai.choice` event. */
    fun agentResponse(text: String, spanId: String = "r1", traceId: String = "t1") = """
        {"traceId":"$traceId","spanId":"$spanId","name":"invoke_agent ExamSpector","scope":{"name":"strands.telemetry.tracer"},
         "startTimeUnixNano":100,"endTimeUnixNano":9000,"status":{"code":"OK"},
         "attributes":{"gen_ai.operation.name":"invoke_agent","session.id":"s1"},
         "events":[{"name":"gen_ai.choice","attributes":{"message":${quote(text)}}}]}
    """.trimIndent()

    /** An `execute_tool` span with inline events (unified telemetry). [status] null omits the attribute. */
    fun toolSpan(
        tool: String,
        spanId: String,
        status: String? = "success",
        traceId: String = "t1",
        start: Long = 200,
        statusCode: String = "OK",
        arguments: String? = """{"stem":"x"}""",
        result: String? = """{"ok":true}""",
    ): String {
        val statusAttr = status?.let { ""","gen_ai.tool.status":"$it"""" }.orEmpty()
        val events = buildList {
            arguments?.let { add("""{"name":"gen_ai.tool.message","attributes":{"content":${quote(it)}}}""") }
            result?.let { add("""{"name":"gen_ai.choice","attributes":{"message":${quote(it)}}}""") }
        }.joinToString(",")
        return """
            {"traceId":"$traceId","spanId":"$spanId","name":"execute_tool $tool","scope":{"name":"strands.telemetry.tracer"},
             "startTimeUnixNano":$start,"status":{"code":"$statusCode"},
             "attributes":{"gen_ai.operation.name":"execute_tool","gen_ai.tool.name":"$tool",
             "gen_ai.tool.call.id":"call-$spanId"$statusAttr},"events":[$events]}
        """.trimIndent()
    }

    fun request(level: String, vararg spans: String, target: String = "null", extra: String = "") = """
        {"schemaVersion":"1.0","evaluatorId":"ev-1","evaluatorName":"E","evaluationLevel":"$level",
         "evaluationInput":{"sessionSpans":[${spans.joinToString(",")}]},
         "evaluationReferenceInputs":[],"evaluationTarget":$target$extra}
    """.trimIndent()

    private fun quote(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
