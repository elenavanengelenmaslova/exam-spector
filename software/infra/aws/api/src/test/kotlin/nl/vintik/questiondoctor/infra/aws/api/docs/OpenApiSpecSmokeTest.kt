package nl.vintik.questiondoctor.infra.aws.api.docs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.yaml.snakeyaml.Yaml
import java.io.File

/**
 * Lint/content smoke tests for the published OpenAPI document at `docs/api/openapi.yaml`.
 *
 * These are deterministic, no-model structural checks (bottom of the testing pyramid): they parse
 * the YAML into a plain map and assert the document is a valid OpenAPI 3.x document that documents
 * the `POST /v1/reviews` operation, the request/response schemas with every enum value, all seven
 * error responses referencing `Error_Response`, and the API-key security scheme.
 *
 * Validates: Requirements 12.1, 12.2, 12.3, 12.4, 12.5.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OpenApiSpecSmokeTest {

    private lateinit var spec: Map<String, Any?>

    @BeforeAll
    fun loadSpec() {
        val file = locateOpenApiDocument()
        assertTrue(file.isFile, "OpenAPI document not found at ${file.absolutePath}")
        @Suppress("UNCHECKED_CAST")
        spec = file.inputStream().use { Yaml().load(it) as Map<String, Any?> }
    }

    // --- Requirement 12.1: valid OpenAPI 3.x describing POST /v1/reviews with its request & responses ---

    @Test
    fun `document declares OpenAPI 3_x`() {
        val version = spec["openapi"] as? String
        assertNotNull(version, "missing top-level `openapi` version field")
        assertTrue(version!!.startsWith("3."), "expected OpenAPI 3.x but was `$version`")
    }

    @Test
    fun `document has info with title and version`() {
        val info = spec.obj("info")
        assertTrue((info["title"] as? String).orEmpty().isNotBlank(), "missing info.title")
        assertTrue((info["version"] as? String).orEmpty().isNotBlank(), "missing info.version")
    }

    @Test
    fun `documents the POST v1 reviews operation with a JSON request body and a 200 success response`() {
        val operation = reviewOperation()
        assertTrue(operation.containsKey("operationId"), "POST /v1/reviews is missing an operationId")

        val requestBody = operation.obj("requestBody")
        val requestContent = requestBody.obj("content")
        assertTrue(
            requestContent.containsKey("application/json"),
            "request body does not declare the application/json media type",
        )
        val requestSchema = requestContent.obj("application/json").obj("schema")
        assertEquals(
            "#/components/schemas/ReviewRequest",
            requestSchema["\$ref"],
            "request body must reference the ReviewRequest schema",
        )

        val success = responses().obj("200")
        val successSchema = success.obj("content").obj("application/json").obj("schema")
        assertEquals(
            "#/components/schemas/ReviewReport",
            successSchema["\$ref"],
            "200 response must reference the ReviewReport schema",
        )
    }

    // --- Requirement 12.2: ReviewRequest schema, Question_Format enum, AnswerOption, ExamContext ---

    @Test
    fun `ReviewRequest schema marks required and optional properties`() {
        val schema = schema("ReviewRequest")
        val required = schema.list("required").map { it as String }.toSet()
        assertTrue(required.containsAll(setOf("stem", "options", "format")), "ReviewRequest required set wrong: $required")

        val properties = schema.obj("properties")
        assertTrue(properties.containsKey("stem"), "ReviewRequest missing `stem`")
        assertTrue(properties.containsKey("options"), "ReviewRequest missing `options`")
        assertTrue(properties.containsKey("format"), "ReviewRequest missing `format`")
        // examContext is optional: present as a property but not in the required set.
        assertTrue(properties.containsKey("examContext"), "ReviewRequest missing optional `examContext`")
        assertTrue("examContext" !in required, "examContext must be optional, not required")

        // options is a bounded array of AnswerOption.
        val options = properties.obj("options")
        assertEquals(2, (options["minItems"] as Number).toInt(), "options minItems must be 2")
        assertEquals(10, (options["maxItems"] as Number).toInt(), "options maxItems must be 10")
        assertEquals(
            "#/components/schemas/AnswerOption",
            options.obj("items")["\$ref"],
            "options items must reference AnswerOption",
        )
    }

    @Test
    fun `Question_Format enum holds exactly SINGLE_ANSWER and MULTIPLE_ANSWER`() {
        val format = schema("ReviewRequest").obj("properties").obj("format")
        val values = format.list("enum").map { it as String }.toSet()
        assertEquals(setOf("SINGLE_ANSWER", "MULTIPLE_ANSWER"), values, "format enum must be exactly the two API values")
    }

    @Test
    fun `AnswerOption schema defines its required structure`() {
        val schema = schema("AnswerOption")
        val required = schema.list("required").map { it as String }.toSet()
        assertTrue(required.containsAll(setOf("id", "text", "isCorrect")), "AnswerOption required set wrong: $required")
        val properties = schema.obj("properties")
        assertTrue(properties.containsKey("explanation"), "AnswerOption should document the optional explanation")
        assertTrue("explanation" !in required, "explanation must be optional")
    }

    @Test
    fun `ExamContext schema documents its optional fields`() {
        val properties = schema("ExamContext").obj("properties")
        val expected = setOf(
            "examName", "examCode", "targetDifficulty", "objective", "styleGuidelines", "referenceMaterial",
        )
        assertTrue(properties.keys.containsAll(expected), "ExamContext missing fields; has ${properties.keys}")
        // Every ExamContext field is optional (supplying none equals omitting the context).
        assertTrue(schema("ExamContext").optionalList("required").isEmpty(), "ExamContext fields must all be optional")
    }

    // --- Requirement 12.3: ReviewReport response enums, each with its complete permitted values ---

    @Test
    fun `ReviewReport response enumerations declare their complete permitted values`() {
        assertEnum(
            "ReviewDimension",
            setOf(
                "FACTUAL_CORRECTNESS",
                "CLARITY_AND_AMBIGUITY",
                "ANSWER_AND_DISTRACTOR_QUALITY",
                "DIFFICULTY_APPROPRIATENESS",
                "EXAM_STYLE_ALIGNMENT",
                "LEARNING_OBJECTIVE_ALIGNMENT",
                "REFERENCE_MATERIAL_SUPPORT",
            ),
        )
        assertEnum(
            "Verdict",
            setOf("PASS", "CONCERNS", "FAIL", "TOO_EASY", "APPROPRIATE", "TOO_DIFFICULT", "INSUFFICIENT_BASIS"),
        )
        assertEnum("EvidenceBasis", setOf("SUPPLIED_GUIDELINES", "MODEL_KNOWLEDGE", "INSUFFICIENT_BASIS"))
        assertEnum("DifficultyLevel", setOf("FOUNDATIONAL", "ASSOCIATE", "PROFESSIONAL", "EXPERT"))
        assertEnum("DepthOfKnowledge", setOf("RECALL", "UNDERSTANDING", "APPLICATION", "ANALYSIS"))
    }

    @Test
    fun `Assessment confidence is a bounded 0 to 1 number`() {
        val confidence = schema("Assessment").obj("properties").obj("confidence")
        assertEquals("number", confidence["type"], "confidence must be a number")
        assertEquals(0.0, (confidence["minimum"] as Number).toDouble(), "confidence minimum must be 0.0")
        assertEquals(1.0, (confidence["maximum"] as Number).toDouble(), "confidence maximum must be 1.0")
    }

    // --- Requirement 12.4: all seven error responses reference Error_Response; single error field ---

    @Test
    fun `every one of the seven error responses references Error_Response`() {
        val responses = responses()
        val errorStatuses = listOf("400", "403", "413", "415", "429", "500", "503")
        for (status in errorStatuses) {
            assertTrue(responses.containsKey(status), "missing documented response for status $status")
            val schema = responses.obj(status).obj("content").obj("application/json").obj("schema")
            assertEquals(
                "#/components/schemas/Error_Response",
                schema["\$ref"],
                "status $status must reference the Error_Response schema",
            )
        }
    }

    @Test
    fun `Error_Response defines a single required human-readable error field`() {
        val schema = schema("Error_Response")
        assertEquals(listOf("error"), schema.list("required").map { it as String }, "Error_Response must require `error`")
        val properties = schema.obj("properties")
        assertEquals(setOf("error"), properties.keys, "Error_Response must have exactly the `error` field")
        assertEquals("string", properties.obj("error")["type"], "`error` must be a string")
    }

    // --- Requirement 12.5: API-key security scheme applied to the operation ---

    @Test
    fun `an apiKey security scheme is declared and applied to the operation`() {
        val schemes = spec.obj("components").obj("securitySchemes")
        val apiKeyScheme = schemes.values
            .filterIsInstance<Map<*, *>>()
            .firstOrNull { it["type"] == "apiKey" }
        assertNotNull(apiKeyScheme, "no apiKey-type security scheme declared under components.securitySchemes")
        assertEquals("header", apiKeyScheme!!["in"], "apiKey scheme must be carried in a header")

        val schemeName = schemes.entries.first { (it.value as? Map<*, *>)?.get("type") == "apiKey" }.key
        val security = reviewOperation().list("security")
        val appliesScheme = security
            .filterIsInstance<Map<*, *>>()
            .any { it.containsKey(schemeName) }
        assertTrue(appliesScheme, "the apiKey scheme `$schemeName` is not applied to POST /v1/reviews")
    }

    // --- helpers ---

    private fun reviewOperation(): Map<String, Any?> = spec.obj("paths").obj("/v1/reviews").obj("post")

    private fun responses(): Map<String, Any?> = reviewOperation().obj("responses")

    private fun schema(name: String): Map<String, Any?> = spec.obj("components").obj("schemas").obj(name)

    private fun assertEnum(schemaName: String, expected: Set<String>) {
        val values = schema(schemaName).list("enum").map { it as String }.toSet()
        assertEquals(expected, values, "enum $schemaName does not declare its complete permitted values")
    }

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any?>.obj(key: String): Map<String, Any?> {
        val value = this[key] ?: error("expected object at `$key` but it was absent")
        return value as? Map<String, Any?> ?: error("expected object at `$key` but was ${value::class.simpleName}")
    }

    private fun Map<String, Any?>.list(key: String): List<Any?> {
        val value = this[key] ?: error("expected list at `$key` but it was absent")
        return value as? List<Any?> ?: error("expected list at `$key` but was ${value::class.simpleName}")
    }

    /** Like [list] but tolerates an absent key by returning an empty list (for genuinely-optional nodes). */
    private fun Map<String, Any?>.optionalList(key: String): List<Any?> {
        val value = this[key] ?: return emptyList()
        return value as? List<Any?> ?: error("expected list at `$key` but was ${value::class.simpleName}")
    }

    private companion object {
        /**
         * Resolves `docs/api/openapi.yaml` by walking up from the test working directory
         * (the module dir under Gradle) to the repository root, so the test is independent of
         * which module it runs from.
         */
        fun locateOpenApiDocument(): File {
            val relative = "docs/api/openapi.yaml"
            var dir: File? = File(".").absoluteFile
            while (dir != null) {
                val candidate = File(dir, relative)
                if (candidate.isFile) return candidate
                dir = dir.parentFile
            }
            error("could not locate $relative walking up from ${File(".").absolutePath}")
        }
    }
}
