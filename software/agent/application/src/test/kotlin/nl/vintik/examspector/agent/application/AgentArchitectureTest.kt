package nl.vintik.examspector.agent.application

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Architecture test for the agent modules (design task 5.9).
 *
 * Requirements 5.1 and 17 — the deterministic decision core (`software:agent:domain` and
 * `software:agent:application`) is pure Kotlin: no AWS SDK, no model client, no agent framework. That is
 * what lets path tests prove that a manipulated agent cannot change a mandatory outcome.
 *
 * Mirrors the inherited `NoPersistenceArchitectureTest` style: structural, deterministic, no model call.
 *
 * 1. **No forbidden imports** in any main or test source of either agent module.
 * 2. **No forbidden dependency** declared in either agent module's `build.gradle.kts`, nor in the
 *    inherited modules they build on (so a forbidden library cannot arrive transitively).
 * 3. **`agent:domain` allow-list**: stdlib, kotlinx-serialization-json and `software:domain` only.
 * 4. **Inward direction only**: inherited modules never depend on, or import from, the agent modules.
 *
 * Validates: Requirements 5.1, 17
 */
class AgentArchitectureTest {

    private val root: File = repositoryRoot()

    @Test
    fun `agent modules import no AWS SDK, model client or agent framework`() {
        val offenders = AGENT_MODULES.flatMap { module ->
            kotlinSources(module).flatMap { file ->
                file.readLines()
                    .map { it.trim() }
                    .filter { it.startsWith("import ") }
                    .filter { line -> FORBIDDEN_IMPORT_PREFIXES.any { line.removePrefix("import ").startsWith(it) } }
                    .map { "${file.relativeTo(root)}: $it" }
            }
        }

        assertTrue(offenders.isEmpty(), "agent modules must stay pure Kotlin (R5.1, R17), but found: $offenders")
    }

    @Test
    fun `agent and inherited core modules declare no AWS SDK, model client or agent framework dependency`() {
        val offenders = (AGENT_MODULES + CORE_MODULES).flatMap { module ->
            declaredDependencies(module)
                .filter { dep -> FORBIDDEN_DEPENDENCY_MARKERS.any { dep.contains(it, ignoreCase = true) } }
                .map { "$module: $it" }
        }

        assertTrue(
            offenders.isEmpty(),
            "decision-core modules must declare no AWS SDK, model client or agent framework (R5.1, R17), " +
                "but found: $offenders",
        )
    }

    @Test
    fun `agent domain depends only on stdlib, kotlinx serialization json and software domain`() {
        val mainDependencies = declaredDependencies(AGENT_DOMAIN)
            .filterNot { it.startsWith("testImplementation(") }
            .map { it.substringAfter("(").substringBeforeLast(")").trim() }
            .toSet()

        assertEquals(
            setOf("project(\":software:domain\")", "\"org.jetbrains.kotlinx:kotlinx-serialization-json\""),
            mainDependencies,
            "agent:domain may depend only on software:domain and kotlinx-serialization-json (R5.1)",
        )
    }

    @Test
    fun `inherited modules do not depend on or import from the agent modules`() {
        val buildOffenders = INHERITED_MODULES.flatMap { module ->
            File(root, "$module/build.gradle.kts").readLines()
                .map { it.substringBefore("//") }
                .filter { it.contains(":software:agent") }
                .map { "$module: ${it.trim()}" }
        }
        val importOffenders = INHERITED_MODULES.flatMap { module ->
            kotlinSources(module).flatMap { file ->
                file.readLines()
                    .filter { it.trim().startsWith("import nl.vintik.examspector.agent") }
                    .map { "${file.relativeTo(root)}: ${it.trim()}" }
            }
        }

        assertTrue(
            buildOffenders.isEmpty() && importOffenders.isEmpty(),
            "inherited modules must not depend on agent modules (R17), but found: " +
                "${buildOffenders + importOffenders}",
        )
    }

    /** Declared (non-comment) dependency lines of a module build script. */
    private fun declaredDependencies(module: String): List<String> =
        File(root, "$module/build.gradle.kts").readLines()
            .map { it.substringBefore("//").trim() }
            .filter { line -> DEPENDENCY_CONFIGURATIONS.any { line.startsWith("$it(") } }

    private fun kotlinSources(module: String): List<File> =
        File(root, "$module/src").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    /** Walk up from the Gradle working directory (module dir or repo root) to the repo root. */
    private fun repositoryRoot(): File =
        generateSequence(File(".").absoluteFile.normalize()) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").isFile }
            ?: error("could not locate settings.gradle.kts from ${File(".").absolutePath}")

    private companion object {
        const val AGENT_DOMAIN = "software/agent/domain"
        val AGENT_MODULES = listOf(AGENT_DOMAIN, "software/agent/application")
        val INHERITED_MODULES = listOf(
            "software/domain",
            "software/application",
            "software/infra/aws/core",
            "software/infra/aws/api",
            "software/infra/aws/review",
        )

        /** Inherited modules the agent core builds on; they must stay free of cloud/model/framework deps too. */
        val CORE_MODULES = listOf("software/domain", "software/application")

        val DEPENDENCY_CONFIGURATIONS = listOf(
            "api", "implementation", "compileOnly", "runtimeOnly",
            "testImplementation", "testCompileOnly", "testRuntimeOnly",
        )

        val FORBIDDEN_IMPORT_PREFIXES = listOf(
            "aws.sdk",
            "aws.smithy",
            "software.amazon",
            "com.amazonaws",
            "ai.koog",
            "ai.grazie",
            "com.strands",
            "strands",
            "dev.langchain4j",
            "langchain",
            "langgraph",
            "org.springframework.ai",
            "crewai",
        )

        val FORBIDDEN_DEPENDENCY_MARKERS = listOf(
            "aws.sdk",
            "software.amazon",
            "com.amazonaws",
            "bedrock",
            "agentcore",
            "koog",
            "strands",
            "langchain",
            "langgraph",
            "spring-ai",
            "springframework.ai",
            "crewai",
            "openai",
            "anthropic",
        )
    }
}
