package nl.vintik.examspector.eval.harness

import kotlinx.coroutines.runBlocking
import nl.vintik.examspector.eval.EvalSuite
import nl.vintik.examspector.eval.RemoteEval
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.ondemand.OnDemandEvaluateGatewayFactory
import nl.vintik.examspector.eval.ondemand.OnDemandEvaluation
import nl.vintik.examspector.eval.pillar.PillarEvaluatorCatalog
import nl.vintik.examspector.eval.prompt.LatencyStats
import nl.vintik.examspector.eval.prompt.PromptEvalSupport
import nl.vintik.examspector.eval.report.RedactionCheck
import nl.vintik.examspector.eval.report.RedactionFingerprints
import nl.vintik.examspector.eval.report.ArtefactVersions
import nl.vintik.examspector.eval.report.ReportBuilder
import nl.vintik.examspector.eval.report.ReportInput
import nl.vintik.examspector.eval.report.ReportWriter
import nl.vintik.examspector.eval.scenario.ScenarioFixtureLoader
import nl.vintik.examspector.eval.verdict.ScenarioOutcomeEvaluator
import nl.vintik.examspector.eval.verdict.toOutcomeInput
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.ServiceLoader
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * FIRST LIVE RUN: scenario SCN-001, one repeat, against the deployed stack. REAL AGENT RUN, REAL COST.
 * What it does, which AWS calls it makes, the IAM it needs and the cost components it will report are
 * written down in docs/testing.md, "First live run". Read that before running it.
 *
 * Inert in build/test/testLocal (remote-eval tag is excluded) and inert in `evalAgent` unless the exact
 * first-run environment is present ([FirstRunGate]): EVAL_AGENT_ENABLED=true EVAL_SCENARIO=SCN-001
 * EVAL_ITERATIONS=1 EVAL_API_BASE_URL=https://<id>.execute-api.eu-west-1.amazonaws.com/<stage>. Run only this
 * class with `--tests '*FirstRunRemoteEval'`; `evalAgent` also tags other remote evals.
 *
 * It requires span collection: no spans means no evaluator input, so the run is reported INCOMPLETE and this
 * test fails; a missing span is never read as a pass.
 */
@RemoteEval
@Tag(EvalSuite.AGENT)
class FirstRunRemoteEval {
    @Test
    fun `SCN-001 one repeat through submit, spans, on-demand evaluation, outcome and report`() {
        val env = System.getenv()
        FirstRunGate.refusal(env)?.let { fail(it) }

        val loaded = ScenarioFixtureLoader.loadAll()
        assertTrue(loaded.problems.isEmpty(), "scenario fixtures have problems: ${loaded.problems.size}; fix them before any run")
        val scenario = assertNotNull(loaded.scenarios.firstOrNull { it.id == FirstRunGate.SCENARIO_ID }, "fixture ${FirstRunGate.SCENARIO_ID} not found")

        val client = load<InspectionClientPortFactory>("InspectionClientPortFactory").create()
        val spans = load<SpanCollectorPortFactory>("SpanCollectorPortFactory").create()
        val ledger = CostLedger(PromptEvalSupport.priceRates(env))
        val evaluation = OnDemandEvaluation(load<OnDemandEvaluateGatewayFactory>("OnDemandEvaluateGatewayFactory").create(), ledger)

        // The custom code-based evaluators: Kotlin Lambdas inside the evaluation service, no judge model.
        // Built-in judge evaluators are left out of the first run so the first measured cost is the agent's alone.
        // The Evaluate API takes deployed ids, never names: EVAL_EVALUATOR_IDS maps one to the other (checked by FirstRunGate).
        val deployedIds = EvaluatorIdMap.parse(env[EvaluatorIdMap.VARIABLE]).getOrThrow()
        val evaluators = PillarEvaluatorCatalog.custom.map { EvaluatorSpec(deployedIds.getValue(it.id), EvaluationLevel.SESSION, scenarioReference = true) }

        val runId = "first-run-${Instant.now().toString().replace(":", "")}"
        val run = runBlocking {
            SubmitAndCollect(client, spans, evaluation, PollPolicy()).run(Submission(runId, scenario, 1), evaluators)
        }

        val redaction = RedactionCheck(RedactionFingerprints().withScenarios(listOf(scenario)))
        // Agent tokens and duration are read from the session's root span, which AWS wrote: measured, not estimated.
        val agentUsage = ledger.recordAgentRun(run)
        // Results arrive under deployed ids; scoring is keyed by catalog name.
        val named = run.copy(evaluations = EvaluatorIdMap.canonicalise(run.evaluations))
        val outcome = ScenarioOutcomeEvaluator.evaluate(scenario, listOf(named.toOutcomeInput(ledger.report())), expectedRepeats = FirstRunGate.REPEATS)
        val document = ReportBuilder.build(
            ReportInput(
                runId = runId, generatedAt = Instant.now(), repeats = FirstRunGate.REPEATS, outcomes = listOf(outcome), cost = ledger.report(),
                agentLatency = LatencyStats.of(listOfNotNull(agentUsage?.latencyMillis)),
                harnessVersion = env["EVAL_HARNESS_VERSION"],
                policyVersion = ArtefactVersions.repoRoot()?.let(ArtefactVersions::policies),
                promptVersion = ArtefactVersions.repoRoot()?.let(ArtefactVersions::prompt),
                explanationRedaction = redaction,
            ),
        )
        val written = ReportWriter(redaction).write(document)
        println("first-run report: ${written.markdown} ${written.json}")

        // The report is written first: a failed run is evidence and must be kept (docs/failure-log.md).
        run.failure?.let { failure ->
            val hint = if (run.sessionId == null && (failure == CollectionFailure.NO_SPANS || failure == CollectionFailure.SESSION_UNAVAILABLE)) {
                " The inspection status carried no session id, so spans cannot be located; see docs/testing.md, \"First live run\", known blocker."
            } else {
                ""
            }
            fail("Collection failed: $failure (inspectionId=${run.inspectionId}, polls=${run.statusPolls}).$hint Record it in docs/failure-log.md before changing anything. Report: ${written.markdown}")
        }
        assertTrue(
            outcome.status.isPass,
            "SCN-001 outcome is ${outcome.status}, not PASS. Record the observed behaviour in docs/failure-log.md before any fix. Report: ${written.markdown}",
        )
    }

    private inline fun <reified T : Any> load(name: String): T =
        ServiceLoader.load(T::class.java).firstOrNull()
            ?: fail("No $name on the classpath: add the software/infra/aws/eval-aws module to the eval test runtime. Nothing was called.")
}
