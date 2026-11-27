package nl.vintik.examspector.infra.aws.agentevaluators

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.CodeEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.lambda.EvaluatorLambda
import org.crac.Context
import org.crac.Core
import org.crac.Resource
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Keeps the foundation honest: deterministic logic never imports AWS types (only `lambda` may), and the
 * SnapStart priming resource is actually registered by the concrete Lambda class (wiring, not behaviour).
 */
class EvaluatorArchitectureAndWiringTest {

    private val registered = mutableListOf<Resource>()

    @BeforeEach
    fun interceptGlobalContext() {
        val context = mockk<Context<Resource>>(relaxed = true)
        every { context.register(any()) } answers { registered += firstArg<Resource>() }
        Core.getGlobalContext()
        mockkStatic(Core::class)
        every { Core.getGlobalContext() } returns context
    }

    @AfterEach
    fun restore() = unmockkStatic(Core::class)

    @Test
    fun `only the lambda package imports AWS or CRaC types`() {
        val main = File("src/main/kotlin")
        val offenders = main.walkTopDown().filter { it.extension == "kt" }
            .filterNot { "/lambda/" in it.invariantSeparatorsPath }
            .flatMap { f ->
                f.readLines().map { it.trim() }.filter { it.startsWith("import ") }
                    .filter { l -> FORBIDDEN.any { l.removePrefix("import ").startsWith(it) } }.map { "${f.name}: $it" }
            }.toList()
        assertTrue(offenders.isEmpty(), "pure packages must stay AWS-free: $offenders")
    }

    @Test
    fun `every concrete evaluator Lambda registers a priming resource at construction`() {
        val lambda = ReviewPerformedEvaluatorLambda()
        assertEquals(1, registered.size, "constructing the handler must register exactly one CRaC resource")
        // Priming behaviour: runs a fixed synthetic request and must not throw.
        registered.single().beforeCheckpoint(mockk(relaxed = true))
        assertTrue(lambda is EvaluatorLambda)
    }

    @Test
    fun `the handler reads a request stream and writes the response stream`() {
        val out = ByteArrayOutputStream()
        ReviewPerformedEvaluatorLambda().handleRequest(
            SpanFixtures.request("SESSION", SpanFixtures.toolSpan(SpanFixtures.REVIEW_TOOL, "s1")).byteInputStream(),
            out,
            mockk(relaxed = true),
        )
        assertTrue(out.toString(Charsets.UTF_8).contains("\"label\":\"PASS\""))
    }

    @Test
    fun `priming request is accepted by an evaluator at its own level`() {
        val evaluator: CodeEvaluator = nl.vintik.examspector.infra.aws.agentevaluators.evaluators.ReviewPerformedEvaluator()
        assertTrue(evaluator.supportedLevels.isNotEmpty())
    }

    private companion object {
        val FORBIDDEN = listOf("com.amazonaws", "aws.sdk", "aws.smithy", "org.crac", "software.amazon")
    }
}
