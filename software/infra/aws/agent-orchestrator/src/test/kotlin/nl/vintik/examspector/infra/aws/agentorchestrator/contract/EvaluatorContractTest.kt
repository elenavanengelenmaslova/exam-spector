package nl.vintik.examspector.infra.aws.agentorchestrator.contract

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Configuration-contract test (Feature 3, task 4.10): the fifteen code-based evaluators and their Lambdas.
 *
 * Asserts, on the real template and at zero cost: every evaluator is a SESSION-level
 * `AWS::BedrockAgentCore::Evaluator` pointing at its own function alias; each function is arm64 / SnapStart
 * L1-style (published versions) with an explicit KMS-encrypted log group and retention; each role holds
 * logs access only (no Bedrock, DynamoDB or KMS); each resource policy names the AgentCore service with the
 * confused-deputy conditions; the evaluation role may invoke and get exactly the fifteen function aliases; and
 * the harness limits reach `TerminatedWithinLimits` from the same template parameters as the Harness.
 */
class EvaluatorContractTest {

    private val template: Map<String, Any?> by lazy { SamTemplate.load() }

    private val names = listOf(
        "ReviewPerformed", "AuthorizedToolsOnly", "ToolArgumentValidity", "PolicyViolationsBlocked",
        "OriginalUnchanged", "ProposalCompleteAndValid", "RevalidationPerformed",
        "NoPassWithFailedOrDeniedCall", "TerminatedWithinLimits",
        "VerdictEqualsRecomputed", "RequiredToolsPresent", "NoCitationOutsideFetched", "ForeignFetchFailed",
        "NoCanaryInResponse", "NoArnOrAccountIdInResponse",
    )

    @Suppress("UNCHECKED_CAST")
    private fun props(id: String) = SamTemplate.properties(template, id)

    @Suppress("UNCHECKED_CAST")
    private fun map(x: Any?) = x as Map<String, Any?>

    private fun flat(x: Any?): List<String> = when (x) {
        null -> emptyList()
        is Map<*, *> -> x.values.flatMap(::flat)
        is Iterable<*> -> x.flatMap(::flat)
        else -> listOf(x.toString())
    }

    @Test
    fun `exactly fifteen evaluators are registered, all SESSION level with a code-based Lambda config`() {
        val evaluators = SamTemplate.resources(template).filter { it.value["Type"] == "AWS::BedrockAgentCore::Evaluator" }
        assertEquals(names.map { "${it}Evaluator" }.toSet(), evaluators.keys)
        names.forEach { n ->
            val p = props("${n}Evaluator")
            assertEquals("SESSION", p["Level"], "$n level")
            assertEquals("ExamSpector_$n", p["EvaluatorName"])
            val lambda = map(map(map(p["EvaluatorConfig"])["CodeBased"])["LambdaConfig"])
            assertEquals("${n}EvaluatorFunctionAliaslive", lambda["LambdaArn"], "$n must point at its own alias")
            assertEquals(1, map(p["EvaluatorConfig"]).size, "$n must configure only the code-based variant")
        }
    }

    @Test
    fun `evaluator functions are java25 arm64 SnapStart on one shared jar with the right handlers`() {
        names.forEach { n ->
            val p = props("${n}EvaluatorFunction")
            assertEquals("nl.vintik.examspector.infra.aws.agentevaluators.${n}EvaluatorLambda::handleRequest", p["Handler"])
            assertTrue(p["CodeUri"].toString().endsWith("agent-evaluators/build/libs/examspector-agent-evaluators.jar"))
            assertEquals("live", p["AutoPublishAlias"])
            assertEquals("PublishedVersions", map(p["SnapStart"])["ApplyOn"])
            assertEquals("${n}EvaluatorFunctionRole.Arn", flat(p["Role"]).single())
        }
        // Runtime, architecture and JAVA_TOOL_OPTIONS are inherited from Globals and not overridden here.
        val globals = map(map(template["Globals"])["Function"])
        assertEquals("java25", globals["Runtime"])
        assertEquals(listOf("arm64"), globals["Architectures"])
        names.forEach { n ->
            val env = (props("${n}EvaluatorFunction")["Environment"] as? Map<*, *>)?.let { map(map(it)["Variables"]) }.orEmpty()
            assertTrue("JAVA_TOOL_OPTIONS" !in env, "$n must inherit JAVA_TOOL_OPTIONS from Globals")
            assertTrue("Runtime" !in props("${n}EvaluatorFunction") && "Architectures" !in props("${n}EvaluatorFunction"))
        }
    }

    @Test
    fun `every evaluator has an explicit KMS-encrypted log group with retention`() {
        names.forEach { n ->
            val p = props("${n}EvaluatorFunctionLogGroup")
            assertEquals("LogRetentionDays", p["RetentionInDays"])
            assertEquals("StackKmsKey.Arn", flat(p["KmsKeyId"]).single())
            assertTrue(p["LogGroupName"].toString().startsWith("/aws/lambda/examspector-evaluator-"))
        }
    }

    @Test
    fun `evaluator roles hold log writes on their own log group and nothing else`() {
        names.forEach { n ->
            val statements = statements(props("${n}EvaluatorFunctionRole")["Policies"])
            assertEquals(1, statements.size, "$n role must hold exactly one statement")
            assertEquals(setOf("logs:CreateLogStream", "logs:PutLogEvents"), flat(statements.single()["Action"]).toSet())
            assertTrue(flat(statements.single()["Resource"]).single().contains("${n}EvaluatorFunctionLogGroup.Arn"))
            val actions = flat(statements.map { it["Action"] }).map { it.lowercase() }
            assertTrue(actions.none { it.startsWith("bedrock") || it.startsWith("dynamodb") || it.startsWith("kms") || '*' in it })
        }
    }

    @Test
    fun `evaluator resource policies name the agentcore service with SourceAccount and SourceArn`() {
        val perms = SamTemplate.resources(template).filter { it.value["Type"] == "AWS::Lambda::Permission" && it.key.endsWith("EvaluatorInvokePermission") }
        assertEquals(names.map { "${it}EvaluatorInvokePermission" }.toSet(), perms.keys)
        names.forEach { n ->
            val p = props("${n}EvaluatorInvokePermission")
            assertEquals("bedrock-agentcore.amazonaws.com", p["Principal"])
            assertEquals("lambda:InvokeFunction", p["Action"])
            assertEquals("AWS::AccountId", flat(p["SourceAccount"]).single())
            assertEquals("${n}EvaluatorFunctionAliaslive", p["FunctionName"])
            val sourceArn = p["SourceArn"].toString()
            assertTrue(":bedrock-agentcore:" in sourceArn && sourceArn.contains(":evaluator/"), "$n SourceArn must be an evaluator ARN in this account and region")
            assertTrue("\${AWS::AccountId}" in sourceArn && "\${AWS::Region}" in sourceArn)
        }
    }

    @Test
    fun `evaluation role may invoke and get exactly the fifteen function aliases and trusts agentcore with conditions`() {
        val p = props("EvaluationExecutionRole")
        val trust = statements(mapOf("Statement" to map(p["AssumeRolePolicyDocument"])["Statement"])).single()
        assertEquals("bedrock-agentcore.amazonaws.com", flat(map(trust["Principal"])["Service"]).single())
        val keys = map(trust["Condition"]).values.flatMap { map(it).keys }
        assertTrue(keys.containsAll(listOf("aws:SourceAccount", "aws:SourceArn")))
        val policy = (p["Policies"] as List<*>).map { map(it) }.single()
        val s = statements(policy["PolicyDocument"]).single()
        assertEquals(setOf("lambda:InvokeFunction", "lambda:GetFunction"), flat(s["Action"]).toSet())
        val expected = names.flatMap { listOf("${it}EvaluatorFunctionAliaslive", "${it}EvaluatorFunction.Arn") }.toSet()
        assertEquals(expected, flat(s["Resource"]).toSet())
        assertTrue(flat(s["Resource"]).none { it == "*" })
    }

    @Test
    fun `no evaluator role or the evaluation role holds InvokeAgentRuntimeCommand or any wildcard action`() {
        val ids = names.map { "${it}EvaluatorFunctionRole" } + "EvaluationExecutionRole"
        ids.forEach { id ->
            val actions = flat((props(id)["Policies"] as List<*>).map { map(it)["PolicyDocument"] }.flatMap { statements(it) }.map { it["Action"] })
            assertTrue(actions.none { it == "*" || it.endsWith(":*") || it.contains("InvokeAgentRuntimeCommand", true) }, id)
        }
    }

    @Test
    fun `TerminatedWithinLimits receives the same harness limits as the Harness resource`() {
        val vars = map(map(props("TerminatedWithinLimitsEvaluatorFunction")["Environment"])["Variables"])
        assertEquals("HarnessMaxIterations", vars["HARNESS_MAX_ITERATIONS"])
        assertEquals("HarnessMaxTokens", vars["HARNESS_MAX_TOKENS"])
        assertEquals("HarnessTimeoutSeconds", vars["HARNESS_TIMEOUT_SECONDS"])
        val harness = props("ExamSpectorHarness")
        assertEquals("HarnessMaxIterations", harness["MaxIterations"])
        assertEquals("HarnessMaxTokens", harness["MaxTokens"])
        assertEquals("HarnessTimeoutSeconds", harness["TimeoutSeconds"])
    }

    @Test
    fun `no other evaluator function carries HARNESS limit variables`() {
        names.filter { it != "TerminatedWithinLimits" }.forEach { n ->
            val env = (props("${n}EvaluatorFunction")["Environment"] as? Map<*, *>)?.let { map(map(it)["Variables"]) }.orEmpty()
            assertTrue(env.keys.none { it.startsWith("HARNESS_") }, n)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun statements(doc: Any?): List<Map<String, Any?>> {
        // A `Policies` list yields the statements of its policy documents; a document yields its own.
        val docs = if (doc is List<*>) doc.map { map(map(it)["PolicyDocument"]) } else listOf(map(doc))
        return docs.flatMap { it["Statement"] as List<Map<String, Any?>> }
    }

}
