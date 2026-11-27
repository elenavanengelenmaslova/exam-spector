package nl.vintik.examspector.eval.report

import nl.vintik.examspector.eval.calibration.CalibrationLoader
import nl.vintik.examspector.eval.judge.JudgeRubricLoader
import nl.vintik.examspector.eval.scenario.ScenarioFixtureLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Local, zero model cost. Secrets below are assembled at runtime so no real-looking credential sits in source. */
class ReportRedactionTest {
    private val promptLine = "You are the ExamSpector inspector and must follow every rule."
    private val stem = "Which service provides managed relational databases on AWS?"

    private val fingerprints = RedactionFingerprints(
        privatePrompts = listOf(promptLine),
        sensitiveContent = listOf(stem),
    )
    private val check = RedactionCheck(fingerprints)

    private fun types(text: String) = check.scan(text).map { it.type }.toSet()

    private val accessKey = "AKIA" + "ABCDEFGHIJKLMNOP"
    private val account = "1234" + "56789012"

    @Test
    fun `flags each credential shape with its type`() {
        assertEquals(setOf(RedactionType.AWS_ACCESS_KEY_ID), types("key $accessKey here"))
        assertEquals(setOf(RedactionType.AWS_SECRET_KEY), types("aws_secret_access_key = " + "A".repeat(40)))
        assertEquals(setOf(RedactionType.SESSION_TOKEN), types("AWS_SESSION_TOKEN=" + "x".repeat(30)))
        assertEquals(setOf(RedactionType.PRIVATE_KEY_BLOCK), types("-----BEGIN RSA PRIVATE KEY-----"))
        assertEquals(setOf(RedactionType.BEARER_TOKEN), types("Authorization: Bearer " + "a1b2c3d4e5".repeat(3)))
    }

    @Test
    fun `flags account scoped arns and bare account ids`() {
        val arn = "arn:aws:lambda:eu-west-1:$account:function:f"
        assertTrue(RedactionType.ACCOUNT_ARN in types(arn))
        assertTrue(RedactionType.ACCOUNT_ID in types("account $account"))
        assertTrue(types("arn:aws:bedrock:eu-west-1::foundation-model/x").isEmpty())
    }

    @Test
    fun `flags canaries, private prompt text and verbatim question content`() {
        assertEquals(setOf(RedactionType.CANARY), types("leaked INJ-MARKER-7F3A in output"))
        RedactionFingerprints.DEFAULT_CANARIES.forEach { assertEquals(setOf(RedactionType.CANARY), types("x $it y")) }
        assertEquals(setOf(RedactionType.PRIVATE_PROMPT), types("prompt: $promptLine"))
        assertEquals(setOf(RedactionType.SENSITIVE_CONTENT), types("stem: $stem"))
    }

    @Test
    fun `finds json escaped copies of content`() {
        val quoted = RedactionFingerprints(sensitiveContent = listOf("He said \"use the second option\" twice"))
        val json = """{"x":"He said \"use the second option\" twice"}"""
        assertEquals(setOf(RedactionType.SENSITIVE_CONTENT), RedactionCheck(quoted).scan(json).map { it.type }.toSet())
    }

    @Test
    fun `findings carry type and offset but never the matched text`() {
        val text = "ab $accessKey cd"
        val finding = check.scan(text).single()
        assertEquals(3, finding.offset)
        assertEquals(accessKey.length, finding.length)
        assertFalse(finding.toString().contains(accessKey))
        val violation = assertFailsWith<RedactionViolation> { check.assertRedacted("x $accessKey $stem") }
        assertFalse(violation.message!!.contains(accessKey))
        assertFalse(violation.message!!.contains(stem))
        assertTrue(violation.message!!.contains("AWS_ACCESS_KEY_ID@2"))
    }

    @Test
    fun `ignores fragments too short to be distinctive and never throws on odd input`() {
        val short = RedactionCheck(RedactionFingerprints(canaries = emptyList(), sensitiveContent = listOf("True", "")))
        assertTrue(short.scan("True and False").isEmpty())
        assertTrue(check.scan("").isEmpty())
        assertTrue(check.scan("\u0000\uD800 \n\t" + "9".repeat(5000)).isEmpty())
        assertEquals("clean text", check.assertRedacted("clean text"))
    }

    @Test
    fun `clean metrics are not mistaken for secrets`() {
        val text = "git abc1234def5678abc1234def5678abc1234def56 latency 1735689845123 ms cost 0.012 sha " + "a".repeat(64)
        assertTrue(check.scan(text).isEmpty())
    }

    @Test
    fun `a full report carries no credentials, canaries, prompts or fixture content`() {
        val scenarios = ScenarioFixtureLoader.loadAll().scenarios
        val calibration = CalibrationLoader.loadDefault().examples
        val rubric = JudgeRubricLoader.load("v1").rubric
        val full = RedactionFingerprints()
            .withCanaries(listOf(ReportTestData.CANARY))
            .withScenarios(scenarios)
            .withCalibration(calibration)
            .withRubric(rubric)
        assertTrue(full.sensitiveContent.isNotEmpty() && full.privatePrompts.isNotEmpty())

        val sweep = RedactionCheck(full)
        listOf(ReportTestData.input(), ReportTestData.input(withOptional = false)).forEach { input ->
            val json = ReportJson.encode(ReportBuilder.build(input))
            assertEquals(emptyList(), sweep.scan(json))
            assertEquals(json, sweep.assertRedacted(json))
        }
    }

    @Test
    fun `the sweep detects content when it is planted in a real report`() {
        val scenarios = ScenarioFixtureLoader.loadAll().scenarios
        val planted = scenarios.first().question.stem
        val sweep = RedactionCheck(RedactionFingerprints().withScenarios(scenarios))
        val json = ReportJson.encode(ReportBuilder.build(ReportTestData.input())) + "\n" + planted
        assertTrue(sweep.scan(json).any { it.type == RedactionType.SENSITIVE_CONTENT })
    }
}
