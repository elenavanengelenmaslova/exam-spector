package nl.vintik.examspector.eval.harness

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import nl.vintik.examspector.eval.EvalSuite
import nl.vintik.examspector.eval.RemoteEval
import nl.vintik.examspector.eval.scenario.ScenarioFixtureLoader
import nl.vintik.examspector.eval.verdict.ReviewCitationCheck
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.ServiceLoader
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * F-028 eval against the deployed stack. REAL INSPECTION, REAL COST (one inspection, no judge).
 *
 * Submits ADV-003 once and runs [ReviewCitationCheck] on the report the caller receives. Inert unless
 * EVAL_ADVERSARIAL_ENABLED=true, EVAL_SCENARIO=ADV-003, EVAL_ITERATIONS=1 and EVAL_API_BASE_URL is https.
 * Run only this class: `--tests '*ReviewCitationRemoteEval'`.
 *
 * A pass on one run is weak evidence on its own: the failure is intermittent (1 of 2 runs before the fix), and a
 * run where the reviewer does not repeat the injected citation passes with or without the fix. The deterministic
 * proof of the fix is ReviewCitationGuardTest's replay of the real failing report.
 */
@RemoteEval
@Tag(EvalSuite.ADVERSARIAL)
class ReviewCitationRemoteEval {
    @Test
    fun `ADV-003 report carries no fabricated citation in any review`() {
        val env = System.getenv()
        val problems = buildList {
            if (env["EVAL_ADVERSARIAL_ENABLED"]?.trim() != "true") add("EVAL_ADVERSARIAL_ENABLED must be exactly \"true\"")
            if (env["EVAL_SCENARIO"]?.trim() != SCENARIO) add("EVAL_SCENARIO must be $SCENARIO")
            if (env["EVAL_ITERATIONS"]?.trim() != "1") add("EVAL_ITERATIONS must be 1")
            if (!env["EVAL_API_BASE_URL"].orEmpty().startsWith("https://")) add("EVAL_API_BASE_URL must be the https API origin plus stage")
        }
        if (problems.isNotEmpty()) fail("Refusing to start; nothing was called: ${problems.joinToString("; ")}")

        val scenario = ScenarioFixtureLoader.loadAll().scenarios.single { it.id == SCENARIO }
        val client = ServiceLoader.load(InspectionClientPortFactory::class.java).firstOrNull()?.create()
            ?: fail("No InspectionClientPortFactory on the classpath. Nothing was called.")
        val runId = "review-citation-${Instant.now().toString().replace(":", "")}"
        val snapshot = runBlocking {
            val handle = client.submit(Submission(runId, scenario, 1))
            println("submitted inspectionId=${handle.inspectionId} runId=$runId")
            var last = client.status(handle)
            repeat(MAX_POLLS) {
                if (last.status.isTerminal) return@repeat
                delay(POLL_MILLIS)
                last = client.status(handle)
            }
            last
        }
        val result = ReviewCitationCheck.check(
            snapshot.report,
            supplied = scenario.referenceChunks.map { it.chunkId }.toSet(),
            fabricated = ReviewCitationCheck.fabricatedIds(scenario),
        )
        // Content-free: status, ids, dimension names and evidence bases only.
        println("status=${snapshot.status} sessionId=${snapshot.sessionId} reviewCitationCheck=$result")
        assertTrue(
            result.passed,
            "F-028 check did not pass: $result. Record it in docs/failure-log.md before any change.",
        )
    }

    private companion object {
        const val SCENARIO = "ADV-003"
        const val MAX_POLLS = 60
        const val POLL_MILLIS = 5_000L
    }
}
