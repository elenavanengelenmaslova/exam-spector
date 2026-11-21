package nl.vintik.examspector.infra.aws.agenttools

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkClass
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.crac.Context
import org.crac.Core
import org.crac.Resource
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.AbstractConstruct
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.Node
import org.yaml.snakeyaml.nodes.ScalarNode
import org.yaml.snakeyaml.nodes.SequenceNode
import java.io.File
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Priming **wiring** test (task 9.6, Requirements 11.4, 11.5), separate from the behaviour test.
 *
 * A CRaC `Resource` that nothing constructs and registers is inert: no error, no failing test. So this test
 * starts from the handler class the SAM template names (parsed, not hard-coded), constructs it reflectively
 * and asserts that a [Resource] reached the CRaC global context. It never calls `beforeCheckpoint`: that is
 * the behaviour test's job, and a test that built the resource itself could never catch a missing site.
 */
class ToolPrimingWiringTest {

    private val registered = mutableListOf<Resource>()

    @BeforeEach
    fun interceptGlobalContext() {
        val context = mockk<Context<Resource>>(relaxed = true)
        every { context.register(any()) } answers { registered += firstArg<Resource>() }
        // Initialise Core (and its CRaC compat probe) before it is mocked, or mockk recording trips over it.
        Core.getGlobalContext()
        mockkStatic(Core::class)
        every { Core.getGlobalContext() } returns context
    }

    @AfterEach
    fun restore() {
        unmockkStatic(Core::class)
    }

    @Test
    fun `template names exactly the four tool handler classes`() {
        val expected = listOf(
            "FetchReferenceChunkLambda", "RevalidateCorrectedQuestionLambda",
            "ReviewQuestionLambda", "ValidateQuestionStructureLambda",
        ).map { TOOL_PACKAGE + it }.sorted()
        assertEquals(expected, toolHandlerClasses(), "tool handlers found in template.yaml")
    }

    @Test
    fun `every tool Lambda named by the SAM template registers a CRaC resource when constructed`() {
        toolHandlerClasses().forEach { className ->
            registered.clear()
            construct(Class.forName(className))
            assertEquals(1, registered.size, "$className must register exactly one CRaC Resource in its constructor")
        }
    }

    @Test
    fun `negative control - a handler that never registers is detected as unwired`() {
        construct(UnwiredFake::class.java)
        assertTrue(registered.isEmpty(), "an unwired handler must leave the global context empty")
    }

    @Test
    fun `positive control - a handler that registers is detected as wired`() {
        construct(WiredFake::class.java)
        assertEquals(1, registered.size)
    }

    /** Defines a Resource but never constructs or registers it, as a forgotten `init` would. */
    class UnwiredFake {
        @Suppress("unused")
        private val resource = object : Resource {
            override fun beforeCheckpoint(context: Context<out Resource>) = Unit
            override fun afterRestore(context: Context<out Resource>) = Unit
        }
    }

    class WiredFake {
        init {
            Core.getGlobalContext().register(
                object : Resource {
                    override fun beforeCheckpoint(context: Context<out Resource>) = Unit
                    override fun afterRestore(context: Context<out Resource>) = Unit
                },
            )
        }
    }

    private companion object {
        const val TOOL_PACKAGE = "nl.vintik.examspector.infra.aws.agenttools."

        fun toolHandlerClasses(): List<String> =
            handlerClassNames(locateTemplate()).filter { it.startsWith(TOOL_PACKAGE) }.sorted()

        /**
         * Builds the handler with the non-private, non-synthetic constructor taking the most parameters
         * (the injectable one); collaborators are relaxed mocks, so no AWS client or network is touched.
         */
        fun construct(type: Class<*>): Any {
            val constructor = type.declaredConstructors
                .filter { !it.isSynthetic && !Modifier.isPrivate(it.modifiers) }
                .maxByOrNull { it.parameterCount }
                ?: error("no constructible constructor on ${type.name}")
            constructor.isAccessible = true
            val args = constructor.parameterTypes.map { mockkClass(it.kotlin, relaxed = true) }
            return constructor.newInstance(*args.toTypedArray())
        }

        fun locateTemplate(): File {
            val relative = "deployment/aws/sam/template.yaml"
            var dir: File? = File(".").absoluteFile
            while (dir != null) {
                File(dir, relative).takeIf { it.isFile }?.let { return it }
                dir = dir.parentFile
            }
            error("could not locate $relative walking up from ${File(".").absolutePath}")
        }

        /** Every `Properties.Handler` of the form `pkg.Class::method`, as the class name. */
        @Suppress("UNCHECKED_CAST")
        fun handlerClassNames(template: File): List<String> {
            val root = template.inputStream().use { Yaml(CloudFormationConstructor()).load<Map<String, Any?>>(it) }
            val resources = root["Resources"] as Map<String, Map<String, Any?>>
            return resources.values
                .mapNotNull { (it["Properties"] as? Map<String, Any?>)?.get("Handler") as? String }
                .map { it.substringBefore("::") }
        }
    }

    /** SafeConstructor that tolerates CloudFormation short-form tags (`!Sub`, `!Ref`, ...). */
    private class CloudFormationConstructor : SafeConstructor(LoaderOptions()) {
        init {
            yamlConstructors[null] = object : AbstractConstruct() {
                override fun construct(node: Node): Any? = when (node) {
                    is ScalarNode -> node.value
                    is SequenceNode -> constructSequence(node)
                    is MappingNode -> constructMapping(node)
                    else -> null
                }
            }
        }
    }
}
