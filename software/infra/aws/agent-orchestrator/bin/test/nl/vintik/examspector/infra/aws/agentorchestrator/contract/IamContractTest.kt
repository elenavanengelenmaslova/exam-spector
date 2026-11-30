package nl.vintik.examspector.infra.aws.agentorchestrator.contract

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Configuration-contract test (task 10.4, Requirements 8.7-8.18, 8.23, 8.24): the IAM boundary of the stack.
 *
 * Every IAM statement in the template is collected (role inline policies, managed policies, SAM function
 * `Policies`, the KMS key policy, and role trust policies) and checked against the design's IAM table. The
 * expected owners and resources are stated here independently of the template, so a drift in either direction
 * fails. Runs on every build; no model, no AWS.
 *
 * Notes on interpretation:
 * - A Wildcard_Grant is an Allow whose Action is exactly `*` or ends in `:*`, or whose Resource is exactly `*`.
 *   Partial wildcards inside an ARN or an action (such as `kms:Encrypt` plus a trailing star, or a log-group
 *   ARN ending in a star) are not.
 * - In a KMS key policy `Resource: "*"` is the only legal value (it means "this key"), so it is not counted as
 *   a resource wildcard there. The Action wildcard still is, and the allow-list below holds exactly one entry.
 */
class IamContractTest {

    private val template: Map<String, Any?> by lazy { SamTemplate.load() }

    @Test
    fun `the real template satisfies the whole IAM contract`() {
        assertEquals(emptyList(), violations(template))
    }

    @Test
    fun `the wildcard allow-list is exactly the KMS root statement and the two ARN-less harness statements`() {
        assertEquals(
            setOf("StackKmsKey/AccountRoot", "HarnessExecutionRole/HarnessXRayTracing", "HarnessExecutionRole/HarnessMetrics"),
            ALLOWED_WILDCARDS,
        )
        val found = collect(template).filter { isWildcardGrant(it) }.map { it.id }.toSet()
        assertEquals(ALLOWED_WILDCARDS, found, "the template's wildcard grants must equal the allow-list exactly")
    }

    @Test
    fun `no statement anywhere matches InvokeAgentRuntimeCommand`() {
        assertEquals(emptyList(), collect(template).filter { grantsRuntimeCommand(it) }.map { it.id })
    }

    @Test
    fun `harness execution role trust names only the agentcore service with SourceAccount and SourceArn`() {
        val trust = collect(template).filter { it.owner == "HarnessExecutionRole" && it.kind == Kind.TRUST }
        assertEquals(1, trust.size)
        assertEquals(listOf("bedrock-agentcore.amazonaws.com"), principalServices(trust.single()))
        assertTrue(trust.single().conditionKeys.containsAll(listOf("aws:SourceAccount", "aws:SourceArn")))
    }

    @Test
    fun `harness execution role invokes only the AgentModelId model and only the gateway`() {
        assertEquals(emptyList(), harnessModelViolations(template))
        assertEquals(setOf("bedrock-agentcore:invokegateway"), actionsOf(template, "HarnessExecutionRole", "bedrock-agentcore:"))
    }

    @Test
    fun `only the runner role holds InvokeHarness, on the harness and endpoint only`() {
        val stmts = collect(template).filter { it.allow && it.actions.any { a -> a.equals("bedrock-agentcore:InvokeHarness", true) } }
        assertEquals(setOf("InspectionRunnerFunctionRole"), stmts.map { it.owner }.toSet())
        assertEquals(setOf("ExamSpectorHarness.Arn", "ExamSpectorHarnessEndpoint.Arn"), stmts.flatMap { it.resources }.toSet())
    }

    @Test
    fun `tool roles follow the design IAM table`() {
        assertEquals(emptyList(), toolRoleViolations(template))
    }

    @Test
    fun `the four tool lambda permissions are restricted to the gateway`() {
        assertEquals(emptyList(), permissionViolations(template))
    }

    @Test
    fun `every kms statement in a role policy is conditioned on kms ViaService`() {
        assertEquals(emptyList(), kmsViolations(template))
    }

    @Test
    fun `no agent-reachable role holds a table write action`() {
        val reachable = TOOL_ROLES.values + setOf("HarnessExecutionRole", "GatewayRole")
        reachable.forEach { role ->
            val writes = ownerActions(template, role).filter { a ->
                a.startsWith("dynamodb:") && WRITE_PREFIXES.any { a.removePrefix("dynamodb:").startsWith(it) }
            }
            assertEquals(emptyList(), writes, "$role must not hold a table write")
            assertEquals(emptyList(), ownerActions(template, role).filter { it.startsWith("dynamodb:") && role !in TABLE_READER_ROLES }, "$role must hold no table action")
        }
    }

    @Test
    fun `fetch review and validate hold GetItem only and revalidate holds no table action`() {
        // F-006/F-007: review and validate load the stored original by inspection id, so they read one item and write nothing.
        listOf("fetch_reference_chunk", "review_question", "validate_question_structure").forEach {
            assertEquals(
                setOf("dynamodb:getitem"),
                ownerActions(template, TOOL_ROLES.getValue(it)).filter { a -> a.startsWith("dynamodb:") }.toSet(),
                it,
            )
        }
        assertEquals(emptySet(), ownerActions(template, TOOL_ROLES.getValue("revalidate_corrected_question")).filter { a -> a.startsWith("dynamodb:") }.toSet())
    }

    @Test
    fun `no statement grants Query, Scan, aws-marketplace or a service wildcard`() {
        val forbidden = collect(template).filter { it.allow && it.kind != Kind.TRUST }.flatMap { s ->
            s.actions.map { it.lowercase() }.filter {
                it == "dynamodb:query" || it == "dynamodb:scan" || it.startsWith("aws-marketplace:") || it == "*" || (it.endsWith(":*") && s.kind != Kind.KEY)
            }.map { "${s.id}: $it" }
        }
        assertEquals(emptyList(), forbidden)
    }

    @Test
    fun `runner holds GetItem and UpdateItem only on the table`() {
        val ddb = ownerActions(template, "InspectionRunnerFunctionRole").filter { it.startsWith("dynamodb:") }.toSet()
        assertEquals(setOf("dynamodb:getitem", "dynamodb:updateitem"), ddb)
    }

    @Test
    fun `negative control - a Query on a tool role is detected`() {
        val t = mutate { addStatement(it, "FetchReferenceChunkFunctionRole", "dynamodb:Query", "InspectionsTable.Arn") }
        assertTrue(violations(t).any { "fetch_reference_chunk" in it })
    }

    // ── negative controls: each doctored template must be detected, the control itself must be clean ──

    @Test
    fun `control - the undoctored copy has no violations`() {
        assertEquals(emptyList(), violations(mutate { }))
    }

    @Test
    fun `negative control - the command-execution action is detected`() {
        val t = mutate { addStatement(it, "HarnessExecutionRole", "bedrock-agentcore:InvokeAgentRuntimeCommand", "ExamSpectorHarness.Arn") }
        assertTrue(violations(t).any { "InvokeAgentRuntimeCommand" in it })
    }

    @Test
    fun `negative control - bedrock-agentcore star is detected`() {
        val t = mutate { addStatement(it, "FetchReferenceChunkFunctionRole", "bedrock-agentcore:*", "ToolGateway.GatewayArn") }
        val v = violations(t)
        assertTrue(v.any { "InvokeAgentRuntimeCommand" in it }, "pattern must be seen as matching the command action")
        assertTrue(v.any { "wildcard" in it })
    }

    @Test
    fun `negative control - a command-matching action pattern is detected`() {
        val t = mutate { addStatement(it, "InspectionRunnerFunctionRole", "bedrock-agentcore:InvokeAgentRuntime*", "ExamSpectorHarness.Arn") }
        assertTrue(violations(t).any { "InvokeAgentRuntimeCommand" in it })
    }

    @Test
    fun `gateway role holds the documented policy engine permissions scoped to engine and gateway`() {
        assertEquals(
            setOf("bedrock-agentcore:getpolicyengine", "bedrock-agentcore:authorizeaction", "bedrock-agentcore:partiallyauthorizeactions"),
            actionsOf(template, "GatewayRole", "bedrock-agentcore:"),
        )
        assertTrue(actionsOf(template, "GatewayPolicyEngineAuthorization", "bedrock-agentcore:").isEmpty())
    }

    @Test
    fun `negative control - a wildcard policy engine resource is detected`() {
        val t = mutate { addStatement(it, "GatewayRole", "bedrock-agentcore:GetPolicyEngine", "*") }
        assertTrue(violations(t).any { "wildcard" in it || "policy engine ARN" in it })
    }

    @Test
    fun `negative control - Resource star is detected`() {
        val t = mutate { addStatement(it, "GatewayRole", "lambda:InvokeFunction", "*") }
        assertTrue(violations(t).any { "wildcard" in it })
    }

    @Test
    fun `negative control - the metrics exception without its namespace condition is detected`() {
        val t = mutate { root -> harnessStatement(root, "HarnessMetrics").remove("Condition") }
        assertTrue(violations(t).any { "HarnessMetrics" in it && "shape" in it })
    }

    @Test
    fun `negative control - an extra action in the X-Ray exception is detected`() {
        val t = mutate { root -> harnessStatement(root, "HarnessXRayTracing")["Action"] = listOf("xray:PutTraceSegments", "xray:*") }
        assertTrue(violations(t).any { "HarnessXRayTracing" in it })
    }

    @Test
    fun `negative control - trust without SourceArn is detected`() {
        val t = mutate { root ->
            @Suppress("UNCHECKED_CAST")
            val cond = trustStatement(root, "HarnessExecutionRole")["Condition"] as MutableMap<String, Any?>
            @Suppress("UNCHECKED_CAST")
            (cond["ArnLike"] as MutableMap<String, Any?>).remove("aws:SourceArn")
        }
        assertTrue(violations(t).any { "SourceArn" in it })
    }

    @Test
    fun `negative control - a second tool role with PutItem is detected`() {
        val t = mutate { addStatement(it, "ReviewQuestionFunctionRole", "dynamodb:PutItem", "InspectionsTable.Arn") }
        val v = violations(t)
        assertTrue(v.any { "write" in it })
        assertTrue(v.any { "DynamoDB" in it })
    }

    @Test
    fun `negative control - a kms statement without ViaService is detected`() {
        val t = mutate { addStatement(it, "InspectionRunnerFunctionRole", "kms:Decrypt", "StackKmsKey.Arn") }
        assertTrue(violations(t).any { "ViaService" in it })
    }

    @Test
    fun `negative control - an extra wildcard in the key policy is detected`() {
        val t = mutate { root ->
            @Suppress("UNCHECKED_CAST")
            val key = SamTemplate.properties(root, "StackKmsKey")["KeyPolicy"] as Map<String, Any?>
            @Suppress("UNCHECKED_CAST")
            (key["Statement"] as MutableList<Any?>) += mutableMapOf<String, Any?>(
                "Sid" to "Extra", "Effect" to "Allow", "Principal" to mutableMapOf("AWS" to "arn:x"),
                "Action" to "kms:*", "Resource" to "*",
            )
        }
        assertTrue(violations(t).any { "wildcard" in it })
    }

    @Test
    fun `the stack key allows CloudWatch alarms to the alert topic, scoped to this account and examspector alarms`() {
        val keyStatements = collect(template).filter { it.kind == Kind.KEY }
        val stmt = keyStatements.singleOrNull { it.sid == CLOUDWATCH_KEY_SID }
        assertTrue(stmt != null, "StackKmsKey must carry a statement with Sid $CLOUDWATCH_KEY_SID")
        assertEquals("StackKmsKey", stmt.owner)
        assertTrue(stmt.allow)
        assertEquals(listOf(CLOUDWATCH_SERVICE), principalServices(stmt))
        assertEquals(CLOUDWATCH_KEY_ACTIONS, stmt.actions.map(String::lowercase).toSet())
        assertEquals(listOf("*"), stmt.resources)
        assertEquals(listOf("AWS::AccountId"), conditionValue(stmt, "StringEquals", "aws:SourceAccount"))
        assertEquals(listOf(CLOUDWATCH_SOURCE_ARN), conditionValue(stmt, "ArnLike", "aws:SourceArn"))
        assertEquals(emptyList(), cloudWatchKeyStatementViolations(keyStatements))
    }

    private fun cloudWatchStatement(sid: String = CLOUDWATCH_KEY_SID, withConditions: Boolean = true): Stmt = Stmt(
        owner = "StackKmsKey",
        kind = Kind.KEY,
        sid = sid,
        raw = buildMap {
            put("Sid", sid)
            put("Effect", "Allow")
            put("Principal", mapOf("Service" to CLOUDWATCH_SERVICE))
            put("Action", listOf("kms:Decrypt", "kms:GenerateDataKey*"))
            put("Resource", "*")
            if (withConditions) {
                put("Condition", mapOf(
                    "StringEquals" to mapOf("aws:SourceAccount" to "AWS::AccountId"),
                    "ArnLike" to mapOf("aws:SourceArn" to CLOUDWATCH_SOURCE_ARN),
                ))
            }
        },
    )

    @Test
    fun `control - a correctly scoped synthetic CloudWatch statement is accepted by the checker`() {
        assertEquals(emptyList(), cloudWatchKeyStatementViolations(listOf(cloudWatchStatement())))
    }

    @Test
    fun `negative control - a CloudWatch statement without the scope conditions is detected even with the right Sid`() {
        val v = cloudWatchKeyStatementViolations(listOf(cloudWatchStatement(withConditions = false)))
        assertTrue(v.any { "aws:SourceAccount" in it }, v.toString())
        assertTrue(v.any { "aws:SourceArn" in it }, v.toString())
    }

    @Test
    fun `negative control - a CloudWatch statement with a different Sid is detected`() {
        val v = cloudWatchKeyStatementViolations(listOf(cloudWatchStatement(sid = "SomethingElse")))
        assertTrue(v.any { "Sid" in it }, v.toString())
    }

    @Test
    fun `negative control - an unscoped CloudWatch key statement injected into the real template is detected`() {
        val t = mutate { root ->
            @Suppress("UNCHECKED_CAST")
            val key = SamTemplate.properties(root, "StackKmsKey")["KeyPolicy"] as Map<String, Any?>
            @Suppress("UNCHECKED_CAST")
            (key["Statement"] as MutableList<Any?>) += cloudWatchStatement(sid = "Unscoped", withConditions = false).raw
        }
        assertTrue(violations(t).any { "cloudwatch" in it }, violations(t).toString())
    }

    // ── model ────────────────────────────────────────────────────────────────────────────────────

    private enum class Kind { POLICY, TRUST, KEY }

    private class Stmt(
        val owner: String,
        val kind: Kind,
        val sid: String?,
        val raw: Map<String, Any?>,
    ) {
        val id: String get() = if (kind == Kind.KEY) "$owner/$sid" else "$owner${if (sid != null) "/$sid" else ""}"
        val allow: Boolean = raw["Effect"]?.toString() == "Allow"
        val actions: List<String> = flat(raw["Action"])
        val hasNotAction: Boolean = raw.containsKey("NotAction") || raw.containsKey("NotResource")
        val resources: List<String> = flat(raw["Resource"])
        val principal: Any? = raw["Principal"]
        val conditionKeys: List<String> =
            (raw["Condition"] as? Map<*, *>)?.values?.flatMap { (it as? Map<*, *>)?.keys.orEmpty().map(Any?::toString) }.orEmpty()
    }

    private companion object {
        /** Tool roles allowed one `GetItem` on the inspection table: fetch (chunks) and review/validate (the stored original). */
        val TABLE_READER_ROLES = setOf("FetchReferenceChunkFunctionRole", "ReviewQuestionFunctionRole", "ValidateQuestionStructureFunctionRole")
        const val RUNTIME_COMMAND = "bedrock-agentcore:invokeagentruntimecommand"
        class WildcardShape(val kind: Kind, val actions: Set<String>, val conditionKeys: List<String> = emptyList())

        /**
         * The only statements allowed on Resource "*", each pinned to its exact shape. Besides the KMS key policy
         * root statement, the two harness statements are a documented, user-approved exception (2026-11-23): the
         * X-Ray and CloudWatch PutMetricData actions support no resource ARN, and the harness emits no spans
         * without them. PutMetricData must keep its cloudwatch:namespace condition.
         */
        val ALLOWED_WILDCARD_SHAPES = mapOf(
            "StackKmsKey/AccountRoot" to WildcardShape(Kind.KEY, setOf("kms:*")),
            "HarnessExecutionRole/HarnessXRayTracing" to WildcardShape(
                Kind.POLICY,
                setOf("xray:puttracesegments", "xray:puttelemetryrecords", "xray:getsamplingrules", "xray:getsamplingtargets"),
            ),
            "HarnessExecutionRole/HarnessMetrics" to WildcardShape(
                Kind.POLICY, setOf("cloudwatch:putmetricdata"), listOf("cloudwatch:namespace"),
            ),
        )
        val ALLOWED_WILDCARDS = ALLOWED_WILDCARD_SHAPES.keys

        /**
         * The one additional key-policy statement that may name `cloudwatch.amazonaws.com` (spec 07, design section 3):
         * it lets alarms publish to the encrypted alert topic. It is allowed by Sid AND by exact scope, so an
         * unscoped statement carrying the right Sid is still a violation. Its `Resource: "*"` means "this key"
         * (mandatory in a key policy), so it is not part of [ALLOWED_WILDCARDS].
         */
        const val CLOUDWATCH_KEY_SID = "CloudWatchAlarmsToAlertTopic"
        const val CLOUDWATCH_SERVICE = "cloudwatch.amazonaws.com"
        val CLOUDWATCH_KEY_ACTIONS = setOf("kms:decrypt", "kms:generatedatakey*")
        const val CLOUDWATCH_SOURCE_ARN =
            "arn:\${AWS::Partition}:cloudwatch:\${AWS::Region}:\${AWS::AccountId}:alarm:examspector-*"

        val TOOL_ROLES = mapOf(
            "review_question" to "ReviewQuestionFunctionRole",
            "validate_question_structure" to "ValidateQuestionStructureFunctionRole",
            "fetch_reference_chunk" to "FetchReferenceChunkFunctionRole",
            "revalidate_corrected_question" to "RevalidateCorrectedQuestionFunctionRole",
        )
        val TOOL_FUNCTIONS = listOf(
            "ReviewQuestionFunction", "ValidateQuestionStructureFunction", "FetchReferenceChunkFunction",
            "RevalidateCorrectedQuestionFunction",
        )
        val BEDROCK_INVOKE_OWNERS = setOf("ReviewFunction", "ReviewQuestionFunctionRole", "RevalidateCorrectedQuestionFunctionRole", "HarnessExecutionRole")
        val AGENTCORE_OWNERS = mapOf(
            "InspectionRunnerFunctionRole" to setOf("bedrock-agentcore:invokeharness", "bedrock-agentcore:invokeagentruntime"),
            "HarnessExecutionRole" to setOf("bedrock-agentcore:invokegateway"),
            "GatewayRole" to setOf("bedrock-agentcore:getpolicyengine", "bedrock-agentcore:authorizeaction", "bedrock-agentcore:partiallyauthorizeactions"),
        )
        val WRITE_PREFIXES = listOf("put", "update", "delete", "batchwrite", "transactwrite")

        fun flat(x: Any?): List<String> = when (x) {
            null -> emptyList()
            is Map<*, *> -> x.values.flatMap(::flat)
            is Iterable<*> -> x.flatMap(::flat)
            else -> listOf(x.toString())
        }

        @Suppress("UNCHECKED_CAST")
        fun statementsOf(doc: Any?): List<Map<String, Any?>> =
            ((doc as? Map<String, Any?>)?.get("Statement") as? List<Map<String, Any?>>).orEmpty()

        @Suppress("UNCHECKED_CAST")
        fun collect(template: Map<String, Any?>): List<Stmt> = buildList {
            SamTemplate.resources(template).forEach { (id, res) ->
                val props = res["Properties"] as? Map<String, Any?> ?: return@forEach
                when (res["Type"]) {
                    "AWS::IAM::Role" -> {
                        statementsOf(props["AssumeRolePolicyDocument"]).forEach { add(Stmt(id, Kind.TRUST, it["Sid"]?.toString(), it)) }
                        (props["Policies"] as? List<Map<String, Any?>>).orEmpty().forEach { p ->
                            statementsOf(p["PolicyDocument"]).forEach { add(Stmt(id, Kind.POLICY, it["Sid"]?.toString(), it)) }
                        }
                    }
                    "AWS::IAM::ManagedPolicy" ->
                        statementsOf(props["PolicyDocument"]).forEach { add(Stmt(id, Kind.POLICY, it["Sid"]?.toString(), it)) }
                    "AWS::Serverless::Function" ->
                        (props["Policies"] as? List<Any?>).orEmpty().forEach { p ->
                            val doc = p as? Map<String, Any?>
                            check(doc != null && doc.containsKey("Statement")) { "$id: unsupported SAM Policies entry; inline Statement required" }
                            statementsOf(doc).forEach { add(Stmt(id, Kind.POLICY, it["Sid"]?.toString(), it)) }
                        }
                    "AWS::KMS::Key" ->
                        statementsOf(props["KeyPolicy"]).forEach { add(Stmt(id, Kind.KEY, it["Sid"]?.toString(), it)) }
                }
            }
        }

        fun isWildAction(s: Stmt) = s.actions.any { it == "*" || it.endsWith(":*") }
        fun isWildcardGrant(s: Stmt): Boolean =
            s.allow && (isWildAction(s) || (s.kind != Kind.KEY && s.resources.contains("*")))

        fun grantsRuntimeCommand(s: Stmt): Boolean = s.allow && s.actions.any { a ->
            if ('*' in a || '?' in a) {
                val regex = a.lowercase().split("*").joinToString(".*") { part -> part.split("?").joinToString(".") { Regex.escape(it) } }
                Regex(regex).matches(RUNTIME_COMMAND)
            } else a.equals(RUNTIME_COMMAND, ignoreCase = true)
        }

        fun principalServices(s: Stmt): List<String> = flat((s.principal as? Map<*, *>)?.get("Service"))

        fun actionsOf(template: Map<String, Any?>, owner: String, prefix: String): Set<String> =
            collect(template).filter { it.owner == owner && it.kind == Kind.POLICY && it.allow }
                .flatMap { it.actions }.map { it.lowercase() }.filter { it.startsWith(prefix) }.toSet()

        fun ownerActions(template: Map<String, Any?>, owner: String): Set<String> =
            collect(template).filter { it.owner == owner && it.kind == Kind.POLICY && it.allow }
                .flatMap { it.actions }.map { it.lowercase() }.toSet()

        fun harnessModelViolations(template: Map<String, Any?>): List<String> {
            val problems = mutableListOf<String>()
            val model = collect(template).filter {
                it.owner == "HarnessExecutionRole" && it.kind == Kind.POLICY && it.allow &&
                    it.actions.any { a -> a.lowercase().startsWith("bedrock:") }
            }
            if (model.isEmpty()) return listOf("harness role has no model invoke statement")
            val allowed = setOf("bedrock:invokemodel", "bedrock:invokemodelwithresponsestream")
            model.forEach { s ->
                if (!s.actions.all { it.lowercase() in allowed }) problems += "${s.id}: model actions beyond invoke"
                val flat = s.resources
                if (flat.any { it == "*" }) problems += "${s.id}: model resource wildcard"
                if ("AgentModelId" !in flat) problems += "${s.id}: model resources do not derive from AgentModelId"
                if (flat.filter { it.startsWith("arn:") }.any { !it.startsWith("arn:\${AWS::Partition}:bedrock:") }) {
                    problems += "${s.id}: a model ARN is not a bedrock ARN"
                }
                if (flat.none { "inference-profile/\${AgentModelId}" in it }) problems += "${s.id}: no inference-profile ARN for AgentModelId"
                if (flat.any { "nova" in it.lowercase() || "foundation-model/*" in it }) problems += "${s.id}: model ARN not scoped to AgentModelId"
            }
            return problems
        }

        fun toolRoleViolations(template: Map<String, Any?>): List<String> {
            val problems = mutableListOf<String>()
            val all = collect(template)
            val roles = TOOL_ROLES.values.toSet()
            // Bedrock invoke: only the two reviewing tool roles (plus the inherited function and the harness role).
            // ApplyGuardrail is screening, not model invocation; its scoping is asserted in GuardrailContractTest.
            val bedrockOwners = all.filter {
                it.allow && it.actions.any { a -> a.lowercase().startsWith("bedrock:") && !a.equals("bedrock:ApplyGuardrail", true) }
            }.map { it.owner }.toSet()
            if (bedrockOwners != BEDROCK_INVOKE_OWNERS) problems += "Bedrock invoke owners are $bedrockOwners, expected $BEDROCK_INVOKE_OWNERS"
            val toolBedrock = bedrockOwners.intersect(roles)
            if (toolBedrock != setOf(TOOL_ROLES.getValue("review_question"), TOOL_ROLES.getValue("revalidate_corrected_question"))) {
                problems += "only review_question and revalidate_corrected_question tool roles may invoke Bedrock, found $toolBedrock"
            }
            // DynamoDB per tool.
            fun ddb(tool: String) = ownerActions(template, TOOL_ROLES.getValue(tool)).filter { it.startsWith("dynamodb:") }.toSet()
            if (ddb("revalidate_corrected_question").isNotEmpty()) {
                problems += "revalidate_corrected_question role must have no DynamoDB access, has ${ddb("revalidate_corrected_question")}"
            }
            listOf("fetch_reference_chunk", "review_question", "validate_question_structure").forEach {
                if (ddb(it) != setOf("dynamodb:getitem")) problems += "$it DynamoDB access must be exactly dynamodb:GetItem, has ${ddb(it)}"
            }
            val writers = TOOL_ROLES.filterValues { role ->
                ownerActions(template, role).any { a -> a.startsWith("dynamodb:") && WRITE_PREFIXES.any { a.removePrefix("dynamodb:").startsWith(it) } }
            }.keys
            if (writers.isNotEmpty()) problems += "no tool role may hold a table write, found $writers"
            // Gateway role.
            // Lambda invoke: only the four tool functions. Policy in AgentCore: GetPolicyEngine on the engine,
            // AuthorizeAction/PartiallyAuthorizeActions on the engine and the exact Gateway (managed policy).
            val gw = all.filter { it.owner == "GatewayRole" && it.kind == Kind.POLICY }
            val gwLambda = gw.filter { s -> s.actions.any { it.startsWith("lambda:") } }
            if (gwLambda.flatMap { it.actions }.toSet() != setOf("lambda:InvokeFunction")) problems += "GatewayRole lambda access must be only lambda:InvokeFunction"
            val expected = TOOL_FUNCTIONS.flatMap { listOf("${it}Aliaslive", "$it.Arn") }.toSet()
            if (gwLambda.flatMap { it.resources }.toSet() != expected) problems += "GatewayRole may invoke only the four tool functions (version and alias)"
            val gwAgentcore = gw.filter { s -> s.actions.any { it.startsWith("bedrock-agentcore:") } }
            if (gwAgentcore.flatMap { it.actions }.toSet() != setOf(
                    "bedrock-agentcore:GetPolicyEngine", "bedrock-agentcore:AuthorizeAction", "bedrock-agentcore:PartiallyAuthorizeActions",
                )
            ) problems += "GatewayRole may hold only GetPolicyEngine, AuthorizeAction and PartiallyAuthorizeActions inline"
            // Must be inline on the role (present before the Gateway is created), never a policy referencing ToolGateway.
            if (all.any { it.owner != "GatewayRole" && it.kind == Kind.POLICY && it.allow && it.actions.any { a -> a.equals("bedrock-agentcore:AuthorizeAction", true) } }) {
                problems += "AuthorizeAction must live on GatewayRole inline, not in a separate policy attached after the Gateway"
            }
            val gwResources = gwAgentcore.flatMap { it.resources }.toSet()
            val gwPattern = "arn:\${AWS::Partition}:bedrock-agentcore:\${AWS::Region}:\${AWS::AccountId}:gateway/examspector-tools-*"
            if (gwResources != setOf("ToolPolicyEngine.PolicyEngineArn", gwPattern)) {
                problems += "GatewayRole AgentCore statements must be scoped to the policy engine ARN and the examspector-tools gateway pattern only, found $gwResources"
            }
            // AgentCore actions only where expected.
            val agentcore = all.filter { it.kind == Kind.POLICY && it.allow && it.actions.any { a -> a.lowercase().startsWith("bedrock-agentcore:") } }
            agentcore.groupBy { it.owner }.forEach { (owner, ss) ->
                val granted = ss.flatMap { it.actions }.map { it.lowercase() }.toSet()
                val permitted = AGENTCORE_OWNERS[owner]
                if (permitted == null) problems += "$owner must not contain bedrock-agentcore actions, has $granted"
                else if (!permitted.containsAll(granted)) problems += "$owner has bedrock-agentcore actions beyond $permitted: $granted"
            }
            // InvokeHarness / InvokeGateway scoping.
            val invokeHarness = all.filter { it.allow && it.actions.any { a -> a.equals("bedrock-agentcore:InvokeHarness", true) } }
            if (invokeHarness.map { it.owner }.toSet() != setOf("InspectionRunnerFunctionRole")) problems += "only the runner role may hold InvokeHarness"
            if (invokeHarness.flatMap { it.resources }.toSet() != setOf("ExamSpectorHarness.Arn", "ExamSpectorHarnessEndpoint.Arn")) {
                problems += "InvokeHarness must be scoped to the harness and endpoint ARNs only"
            }
            val invokeGateway = all.filter { it.allow && it.actions.any { a -> a.equals("bedrock-agentcore:InvokeGateway", true) } }
            if (invokeGateway.map { it.owner }.toSet() != setOf("HarnessExecutionRole")) problems += "only the harness role may hold InvokeGateway"
            if (invokeGateway.flatMap { it.resources } != listOf("ToolGateway.GatewayArn")) problems += "InvokeGateway must be scoped to the Gateway ARN only"
            return problems
        }

        @Suppress("UNCHECKED_CAST")
        fun permissionViolations(template: Map<String, Any?>): List<String> {
            // Evaluator Lambda permissions (principal AgentCore Evaluations, not the Gateway) are asserted
            // separately in EvaluatorContractTest; this check covers the Gateway-invoked tool functions only.
            val perms = SamTemplate.resources(template)
                .filter { it.value["Type"] == "AWS::Lambda::Permission" && !it.key.endsWith("EvaluatorInvokePermission") }
            val problems = mutableListOf<String>()
            val covered = mutableSetOf<String>()
            perms.forEach { (id, res) ->
                val p = res["Properties"] as Map<String, Any?>
                if (p["Principal"]?.toString() != "bedrock-agentcore.amazonaws.com") problems += "$id: principal must be bedrock-agentcore.amazonaws.com"
                if (p["Action"]?.toString() != "lambda:InvokeFunction") problems += "$id: action must be lambda:InvokeFunction"
                if (p["SourceAccount"] == null) problems += "$id: SourceAccount missing"
                if (flat(p["SourceArn"]) != listOf("ToolGateway.GatewayArn")) problems += "$id: SourceArn must be the Gateway ARN"
                covered += flat(p["FunctionName"])
            }
            if (covered != TOOL_FUNCTIONS.map { "${it}Aliaslive" }.toSet() || perms.size != 4) {
                problems += "lambda permissions must cover exactly the four tool function aliases, found $covered"
            }
            return problems
        }

        /** The value of one condition key under one operator, flattened (CloudFormation intrinsics already resolved to scalars). */
        private fun conditionValue(s: Stmt, operator: String, key: String): List<String> =
            flat(((s.raw["Condition"] as? Map<*, *>)?.get(operator) as? Map<*, *>)?.get(key))

        /**
         * Every key-policy statement that names the CloudWatch service must be the one allowed statement, exactly:
         * right Sid, the service as the only principal, the two actions, Resource "*", and both conditions with
         * the alarm ARN limited to `examspector-*`.
         */
        fun cloudWatchKeyStatementViolations(statements: List<Stmt>): List<String> =
            statements.filter { it.kind == Kind.KEY && CLOUDWATCH_SERVICE in principalServices(it) }.flatMap { s ->
                buildList {
                    if (s.sid != CLOUDWATCH_KEY_SID) add("${s.id}: cloudwatch.amazonaws.com key statement must have Sid $CLOUDWATCH_KEY_SID")
                    if (!s.allow || principalServices(s) != listOf(CLOUDWATCH_SERVICE) ||
                        (s.principal as? Map<*, *>)?.keys?.map(Any?::toString) != listOf("Service")
                    ) add("${s.id}: cloudwatch key statement principal must be exactly the service $CLOUDWATCH_SERVICE")
                    if (s.actions.map(String::lowercase).toSet() != CLOUDWATCH_KEY_ACTIONS) add("${s.id}: cloudwatch key statement actions must be exactly kms:Decrypt and kms:GenerateDataKey*")
                    if (s.resources != listOf("*") || s.hasNotAction) add("${s.id}: cloudwatch key statement Resource must be exactly \"*\"")
                    if (conditionValue(s, "StringEquals", "aws:SourceAccount") != listOf("AWS::AccountId")) add("${s.id}: cloudwatch key statement missing StringEquals aws:SourceAccount = AWS::AccountId")
                    if (conditionValue(s, "ArnLike", "aws:SourceArn") != listOf(CLOUDWATCH_SOURCE_ARN)) add("${s.id}: cloudwatch key statement aws:SourceArn must be limited to examspector-* alarms")
                    if (s.conditionKeys.size != 2) add("${s.id}: cloudwatch key statement must carry exactly the two scope conditions")
                }
            }

        fun kmsViolations(template: Map<String, Any?>): List<String> =
            collect(template).filter { it.kind == Kind.POLICY && it.allow && it.actions.any { a -> a.lowercase().startsWith("kms:") } }
                .filter { "kms:ViaService" !in it.conditionKeys }
                .map { "${it.id}: kms statement without kms:ViaService" }

        fun violations(template: Map<String, Any?>): List<String> {
            val problems = mutableListOf<String>()
            val all = collect(template)
            all.filter { it.hasNotAction && it.allow }.forEach { problems += "${it.id}: NotAction/NotResource grants are not allowed" }
            all.filter { grantsRuntimeCommand(it) }.forEach { problems += "${it.id}: grants bedrock-agentcore:InvokeAgentRuntimeCommand (or a pattern matching it)" }
            val wild = all.filter { isWildcardGrant(it) }.map { it.id }.toSet()
            (wild - ALLOWED_WILDCARDS).forEach { problems += "$it: wildcard grant (Action '*' / 'service:*' or Resource '*')" }
            (ALLOWED_WILDCARDS - wild).forEach { problems += "$it: allow-list entry no longer present; remove it from the allow-list" }
            all.filter { it.id in ALLOWED_WILDCARDS }.forEach { s ->
                val expected = ALLOWED_WILDCARD_SHAPES.getValue(s.id)
                if (s.kind != expected.kind || s.actions.map(String::lowercase).toSet() != expected.actions ||
                    s.resources != listOf("*") || !s.conditionKeys.containsAll(expected.conditionKeys)
                ) problems += "${s.id}: allow-list entry changed shape"
            }
            all.filter { it.kind == Kind.KEY && it.id !in ALLOWED_WILDCARDS }.forEach { s ->
                if (s.conditionKeys.isEmpty()) problems += "${s.id}: non-root key policy statement without a Condition"
                if (flat((s.principal as? Map<*, *>)?.get("AWS")).contains("*") &&
                    !s.conditionKeys.containsAll(listOf("kms:ViaService", "kms:CallerAccount"))
                ) problems += "${s.id}: Principal '*' needs kms:ViaService and kms:CallerAccount"
            }
            // Trust: any role trusting AgentCore needs SourceAccount and SourceArn; no trust principal is '*'.
            all.filter { it.kind == Kind.TRUST }.forEach { s ->
                if (flat((s.principal as? Map<*, *>)?.values).contains("*")) problems += "${s.id}: trust principal '*'"
                if ("bedrock-agentcore.amazonaws.com" in principalServices(s)) {
                    if ("aws:SourceAccount" !in s.conditionKeys) problems += "${s.owner}: trust missing aws:SourceAccount"
                    if ("aws:SourceArn" !in s.conditionKeys) problems += "${s.owner}: trust missing aws:SourceArn"
                }
            }
            all.filter { it.owner == "HarnessExecutionRole" && it.kind == Kind.TRUST }.forEach { s ->
                if (principalServices(s) != listOf("bedrock-agentcore.amazonaws.com")) problems += "HarnessExecutionRole: trust must name only bedrock-agentcore.amazonaws.com"
            }
            problems += cloudWatchKeyStatementViolations(all)
            problems += harnessModelViolations(template)
            problems += toolRoleViolations(template)
            problems += permissionViolations(template)
            problems += kmsViolations(template)
            return problems
        }

        // ── doctoring helpers ──────────────────────────────────────────────────────────────────

        fun deepCopy(x: Any?): Any? = when (x) {
            is Map<*, *> -> LinkedHashMap<String, Any?>().also { m -> x.forEach { (k, v) -> m[k.toString()] = deepCopy(v) } }
            is List<*> -> ArrayList<Any?>().also { l -> x.forEach { l += deepCopy(it) } }
            else -> x
        }

        @Suppress("UNCHECKED_CAST")
        fun mutate(change: (MutableMap<String, Any?>) -> Unit): Map<String, Any?> =
            (deepCopy(SamTemplate.load()) as MutableMap<String, Any?>).also(change)

        @Suppress("UNCHECKED_CAST")
        fun harnessStatement(root: Map<String, Any?>, sid: String): MutableMap<String, Any?> {
            val policy = (SamTemplate.properties(root, "HarnessExecutionRole")["Policies"] as List<MutableMap<String, Any?>>).first()
            val doc = policy["PolicyDocument"] as Map<String, Any?>
            return (doc["Statement"] as List<MutableMap<String, Any?>>).first { it["Sid"] == sid }
        }

        @Suppress("UNCHECKED_CAST")
        fun trustStatement(root: Map<String, Any?>, role: String): MutableMap<String, Any?> {
            val doc = SamTemplate.properties(root, role)["AssumeRolePolicyDocument"] as Map<String, Any?>
            return (doc["Statement"] as List<MutableMap<String, Any?>>).first()
        }

        @Suppress("UNCHECKED_CAST")
        fun addStatement(root: Map<String, Any?>, role: String, action: String, resource: String) {
            val policy = (SamTemplate.properties(root, role)["Policies"] as List<MutableMap<String, Any?>>).first()
            val doc = policy["PolicyDocument"] as Map<String, Any?>
            (doc["Statement"] as MutableList<Any?>) += mutableMapOf<String, Any?>(
                "Sid" to "Doctored", "Effect" to "Allow", "Action" to action, "Resource" to resource,
            )
        }
    }
}
