package nl.vintik.examspector.infra.aws.agentorchestrator.contract

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Configuration-contract test (task 11.4, Requirements 18.2, 18.4, 18.14): the screening Guardrail is declared,
 * only the Runner may apply it and only on that one guardrail, and the Runner receives server-owned screening
 * configuration with `DETECT` as the default mode. Zero model cost, no AWS.
 */
class GuardrailContractTest {

    private val template: Map<String, Any?> by lazy { SamTemplate.load() }

    @Suppress("UNCHECKED_CAST")
    private fun applyGuardrailStatements(t: Map<String, Any?>): List<Pair<String, Map<String, Any?>>> =
        SamTemplate.resources(t).filter { it.value["Type"] == "AWS::IAM::Role" }.flatMap { (id, res) ->
            val props = res["Properties"] as Map<String, Any?>
            (props["Policies"] as? List<Map<String, Any?>>).orEmpty().flatMap { p ->
                val doc = p["PolicyDocument"] as Map<String, Any?>
                (doc["Statement"] as List<Map<String, Any?>>).map { id to it }
            }
        }.filter { (_, s) -> actions(s).any { it.startsWith("bedrock:applyguardrail") || it == "bedrock:*" || it == "*" } }

    private fun actions(s: Map<String, Any?>): List<String> =
        when (val a = s["Action"]) { is List<*> -> a.map { it.toString().lowercase() }; null -> emptyList(); else -> listOf(a.toString().lowercase()) }

    @Test
    fun `guardrail has a prompt-attack input filter and sensitive-information output filters, and a pinned version`() {
        val g = SamTemplate.properties(template, "ExamSpectorGuardrail")
        val filters = (g["ContentPolicyConfig"] as Map<*, *>)["FiltersConfig"] as List<*>
        assertTrue(filters.any { (it as Map<*, *>)["Type"] == "PROMPT_ATTACK" })
        val pii = (g["SensitiveInformationPolicyConfig"] as Map<*, *>)["PiiEntitiesConfig"] as List<*>
        assertTrue(pii.isNotEmpty() && pii.all { (it as Map<*, *>)["OutputEnabled"] == true })
        assertEquals("AWS::Bedrock::GuardrailVersion", SamTemplate.resources(template)["ExamSpectorGuardrailVersion"]?.get("Type"))
    }

    @Test
    fun `only the runner role holds ApplyGuardrail, on the one guardrail ARN`() {
        val stmts = applyGuardrailStatements(template)
        assertEquals(listOf("InspectionRunnerFunctionRole"), stmts.map { it.first })
        val s = stmts.single().second
        assertEquals(listOf("bedrock:applyguardrail"), actions(s))
        assertEquals("ExamSpectorGuardrail.GuardrailArn", s["Resource"].toString())
    }

    @Test
    fun `runner environment carries guardrail id, pinned version and screening mode`() {
        @Suppress("UNCHECKED_CAST")
        val env = ((SamTemplate.properties(template, "InspectionRunnerFunction")["Environment"] as Map<String, Any?>)["Variables"]) as Map<String, Any?>
        assertEquals("ExamSpectorGuardrail.GuardrailId", env["GUARDRAIL_ID"].toString())
        assertEquals("ExamSpectorGuardrailVersion.Version", env["GUARDRAIL_VERSION"].toString())
        assertEquals("ScreeningMode", env["SCREENING_MODE"].toString())
    }

    @Test
    fun `screening mode defaults to DETECT and allows only OFF, DETECT, ENFORCE`() {
        @Suppress("UNCHECKED_CAST")
        val p = (template["Parameters"] as Map<String, Map<String, Any?>>).getValue("ScreeningMode")
        assertEquals("DETECT", p["Default"])
        assertEquals(listOf("OFF", "DETECT", "ENFORCE"), (p["AllowedValues"] as List<*>).map { it.toString() })
    }

    @Test
    fun `no other function receives screening environment`() {
        SamTemplate.resources(template).filter { it.value["Type"] == "AWS::Serverless::Function" && it.key != "InspectionRunnerFunction" }
            .forEach { (id, res) ->
                val flat = (res["Properties"] as Map<*, *>).toString()
                assertTrue("GUARDRAIL_ID" !in flat && "SCREENING_MODE" !in flat, "$id must not carry screening configuration")
            }
    }
}
