package nl.vintik.questiondoctor.infra.aws.api.error

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * Unit tests for [ErrorResponder.error], the single `{"error": "<message>"}` envelope used by every
 * in-Lambda exit (400, 415, 500, 503).
 *
 * These are deterministic, no-model structural checks (bottom of the testing pyramid). For each
 * in-Lambda status they assert that the response carries that status code, sets
 * `Content-Type: application/json`, and that the body parses to a JSON object with exactly one
 * top-level key `error` holding a non-empty string and no additional top-level fields.
 *
 * Validates: Requirements 1.6, 9.1, 9.3.
 */
class ErrorResponderTest {

    private val json = Json

    @ParameterizedTest
    @ValueSource(ints = [400, 415, 500, 503])
    fun `error response carries the requested status code`(status: Int) {
        val response = ErrorResponder.error(status, "The request could not be processed.")

        assertEquals(status, response.statusCode)
    }

    @ParameterizedTest
    @ValueSource(ints = [400, 415, 500, 503])
    fun `error response sets the JSON content type`(status: Int) {
        val response = ErrorResponder.error(status, "The request could not be processed.")

        val headers = response.headers
        assertNotNull(headers, "error response must carry headers")
        assertEquals("application/json", headers["Content-Type"])
    }

    @ParameterizedTest
    @ValueSource(ints = [400, 415, 500, 503])
    fun `error response body is an object with exactly one non-empty error field`(status: Int) {
        val message = "The request could not be processed."
        val response = ErrorResponder.error(status, message)

        val body = response.body
        assertNotNull(body, "error response must carry a body")

        val parsed = json.parseToJsonElement(body)
        val obj = assertInstanceOf(JsonObject::class.java, parsed, "body must be a JSON object")

        assertEquals(setOf("error"), obj.keys, "body must have exactly one top-level key: error")

        val errorElement = obj["error"]
        val errorPrimitive = assertInstanceOf(
            JsonPrimitive::class.java,
            errorElement,
            "error must be a JSON string",
        )
        assertTrue(errorPrimitive.isString, "error must be a JSON string, not a number or boolean")

        val errorValue = errorElement!!.jsonPrimitive.content
        assertFalse(errorValue.isBlank(), "error message must be non-empty")
        assertEquals(message, errorValue)
    }
}
