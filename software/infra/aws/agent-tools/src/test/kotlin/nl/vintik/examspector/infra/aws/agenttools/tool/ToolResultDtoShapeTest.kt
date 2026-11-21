package nl.vintik.examspector.infra.aws.agenttools.tool

import kotlinx.serialization.json.JsonElement
import java.lang.reflect.Field
import java.lang.reflect.GenericArrayType
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Reflective shape test (Requirements 13.1, 18.7): no tool result DTO, nor any type reachable from one,
 * declares a `Map`, `JsonElement` or `Throwable` field. A free-form map or element could carry caller content
 * or exception text past the content-free contract; the Gateway schema could not describe it either.
 * Zero model cost, no AWS.
 */
class ToolResultDtoShapeTest {

    private val resultDtos: List<Class<*>> = listOf(
        ValidateQuestionStructureOutput::class.java,
        ReviewQuestionOutput::class.java,
        FetchReferenceChunkOutput::class.java,
        RevalidateCorrectedQuestionOutput::class.java,
        StructuralViolationDto::class.java,
    )

    @Test
    fun `no tool result DTO declares a Map, JsonElement or Throwable field`() {
        val problems = resultDtos.flatMap { violations(it) }
        assertEquals(emptyList(), problems, "forbidden field types reachable from tool results")
    }

    @Test
    fun `negative control - a DTO with forbidden fields is detected`() {
        val found = violations(Forbidden::class.java)
        assertTrue(found.any { "attributes" in it && "Map" in it }, "Map not detected: $found")
        assertTrue(found.any { "raw" in it && "JsonElement" in it }, "JsonElement not detected: $found")
        assertTrue(found.any { "error" in it && "Throwable" in it }, "Throwable not detected: $found")
        assertTrue(found.any { "nested" in it }, "a forbidden field behind a generic argument was not detected: $found")
    }

    @Test
    fun `positive control - a clean DTO is accepted`() {
        assertEquals(emptyList(), violations(Clean::class.java))
    }

    class Forbidden(
        val attributes: Map<String, String>,
        val raw: JsonElement,
        val error: Exception,
        val nested: List<Holder>,
    )

    class Holder(val cause: Throwable)

    class Clean(val id: String, val items: List<String>)

    private fun violations(root: Class<*>): List<String> {
        val problems = mutableListOf<String>()
        visit(root, root.simpleName, problems, mutableSetOf())
        return problems
    }

    private fun visit(type: Type, path: String, problems: MutableList<String>, seen: MutableSet<Class<*>>) {
        when (type) {
            is ParameterizedType -> (listOf(type.rawType) + type.actualTypeArguments).forEach { visit(it, path, problems, seen) }
            is GenericArrayType -> visit(type.genericComponentType, path, problems, seen)
            is WildcardType -> (type.upperBounds + type.lowerBounds).forEach { visit(it, path, problems, seen) }
            is Class<*> -> when {
                type.isArray -> visit(type.componentType, path, problems, seen)
                else -> {
                    val forbidden = FORBIDDEN.firstOrNull { it.isAssignableFrom(type) }
                    if (forbidden != null) {
                        problems += "$path: ${type.name} is a ${forbidden.simpleName}"
                    } else if (type.name.startsWith(PROJECT_PREFIX) && seen.add(type)) {
                        type.declaredFields.filterNot(::skip).forEach {
                            visit(it.genericType, "$path.${it.name}", problems, seen)
                        }
                        // A sealed hierarchy's subclasses are part of the shape too.
                        type.permittedSubclasses?.forEach { visit(it, "$path/${it.simpleName}", problems, seen) }
                    }
                }
            }
        }
    }

    private fun skip(field: Field): Boolean =
        field.isSynthetic || Modifier.isStatic(field.modifiers)

    private companion object {
        const val PROJECT_PREFIX = "nl.vintik.examspector."
        val FORBIDDEN: List<Class<*>> = listOf(Map::class.java, JsonElement::class.java, Throwable::class.java)
    }
}
