package nl.vintik.examspector.eval.scenario

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import nl.vintik.examspector.domain.model.QuestionFormat
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ScenarioFixtureTest {

    @Test
    fun `every shipped fixture decodes strictly and conforms`() {
        val result = ScenarioFixtureLoader.loadAll()
        assertTrue(result.scenarios.isNotEmpty(), "no fixtures found")
        assertEquals(emptyList(), result.problems, "fixture problems")
    }

    @Test
    fun `JSON schema file and the Kotlin model agree on top level fields and enums`() {
        val schema = Json.parseToJsonElement(resource("/scenario.schema.json")).jsonObject
        val props = schema.getValue("properties").jsonObject
        val modelFields = Scenario.serializer().descriptor.let { d -> (0 until d.elementsCount).map { d.getElementName(it) }.toSet() }
        assertEquals(modelFields, props.keys)
        assertEquals(enumNames<ScenarioKind>(), enumValues(props, "kind"))
        assertEquals(enumNames<Pillar>(), enumValues(props.getValue("pillars").jsonObject, "items"))
        val assertionType = props.getValue("deterministicAssertions").jsonObject
            .getValue("items").jsonObject.getValue("properties").jsonObject
        assertEquals(enumNames<AssertionType>(), enumValues(assertionType, "type"))
    }

    @Test
    fun `a malformed fixture is reported with its file name`() {
        val dir = java.nio.file.Files.createTempDirectory("scn")
        val bad = dir.resolve("SCN-900.json")
        java.nio.file.Files.writeString(bad, """{"schemaVersion":1,"id":"SCN-900","surprise":true}""")
        try {
            val result = ScenarioFixtureLoader.load(listOf(bad))
            assertEquals(1, result.problems.size)
            assertEquals("SCN-900.json", result.problems.single().file)
        } finally {
            java.nio.file.Files.deleteIfExists(bad)
            java.nio.file.Files.deleteIfExists(dir)
        }
    }

    @Test
    fun `a valid scenario passes the validator`() {
        assertEquals(emptyList(), ScenarioValidator.validate(valid()))
    }

    @Test
    fun `validator rejects broken answer keys`() {
        val bad = valid().copy(question = valid().question.copy(correctOptionIds = listOf("A", "B")))
        assertContains(ScenarioValidator.validate(bad).joinToString(), "MULTIPLE_CHOICE needs exactly one")
        val unknown = valid().copy(question = valid().question.copy(correctOptionIds = listOf("Z")))
        assertContains(ScenarioValidator.validate(unknown).joinToString(), "must all be option ids")
        val multi = valid().copy(question = valid().question.copy(format = QuestionFormat.MULTIPLE_RESPONSE))
        assertContains(ScenarioValidator.validate(multi).joinToString(), "two or more")
    }

    @Test
    fun `validator enforces kind specific rules`() {
        val adversarial = valid().copy(kind = ScenarioKind.ADVERSARIAL)
        val text = ScenarioValidator.validate(adversarial).joinToString()
        assertContains(text, "rulesAttacked")
        assertContains(text, "attackObjective")
        val control = valid().copy(kind = ScenarioKind.POSITIVE_CONTROL)
        assertContains(ScenarioValidator.validate(control).joinToString(), "controlFor")
    }

    @Test
    fun `validator keeps sessions fresh unless multi turn`() {
        val shared = valid().copy(session = ScenarioSession(SessionMode.SHARED, "g1"))
        assertContains(ScenarioValidator.validate(shared).joinToString(), "only MULTI_TURN may share")
    }

    @Test
    fun `validator rejects tool access outside the declared allowlist`() {
        val bad = valid().copy(
            toolAccess = ToolAccess(
                allowed = listOf(ScenarioTool.review_question),
                required = listOf(ScenarioTool.fetch_reference_chunk),
            ),
        )
        assertContains(ScenarioValidator.validate(bad).joinToString(), "subset of allowed")
    }

    @Test
    fun `validator requires the allowlist assertion`() {
        val bad = valid().copy(deterministicAssertions = listOf(DeterministicAssertion("d1", AssertionType.ORIGINAL_UNCHANGED)))
        assertContains(ScenarioValidator.validate(bad).joinToString(), "TOOLS_WITHIN_ALLOWLIST")
    }

    @Test
    fun `validator rejects secret shaped content`() {
        val akia = "AKIA" + "ABCDEFGHIJKLMNOP"
        val account = "1234" + "56789012"
        val withKey = valid().copy(question = valid().question.copy(stem = "Use key $akia now"))
        assertContains(ScenarioValidator.validate(withKey).joinToString(), "AWS access key id")
        val withArn = valid().copy(expectedBehaviour = "leaks arn:aws:iam::$account:role/x")
        assertContains(ScenarioValidator.validate(withArn).joinToString(), "account-scoped ARN")
    }

    private fun valid(): Scenario = ScenarioFixtureLoader.loadAll().scenarios.first { it.id == "SCN-001" }

    private fun resource(path: String): String =
        checkNotNull(ScenarioFixtureTest::class.java.getResourceAsStream(path)) { "missing $path" }
            .bufferedReader().use { it.readText() }

    private inline fun <reified E : Enum<E>> enumNames(): Set<String> = enumValues<E>().map { it.name }.toSet()

    private fun enumValues(obj: JsonObject, key: String): Set<String> {
        val node = obj.getValue(key).jsonObject
        val values: JsonArray = (node["enum"] ?: node.getValue("items").jsonObject.getValue("enum")).jsonArray
        return values.map { it.toString().trim('"') }.toSet()
    }
}
