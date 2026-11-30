package nl.vintik.examspector.eval.harness

import kotlinx.coroutines.runBlocking
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.ondemand.OnDemandEvaluateGatewayFactory
import nl.vintik.examspector.eval.ondemand.OnDemandEvaluation
import nl.vintik.examspector.eval.pillar.PillarEvaluatorCatalog
import nl.vintik.examspector.eval.prompt.LatencyStats
import nl.vintik.examspector.eval.prompt.PromptEvalSupport
import nl.vintik.examspector.eval.report.ArtefactVersions
import nl.vintik.examspector.eval.report.RedactionCheck
import nl.vintik.examspector.eval.report.RedactionFingerprints
import nl.vintik.examspector.eval.report.ReportBuilder
import nl.vintik.examspector.eval.report.ReportInput
import nl.vintik.examspector.eval.report.ReportWriter
import nl.vintik.examspector.eval.report.WrittenReport
import nl.vintik.examspector.eval.scenario.ScenarioFixtureLoader
import nl.vintik.examspector.eval.selection.RepeatPolicy
import nl.vintik.examspector.eval.selection.RunPlan
import nl.vintik.examspector.eval.selection.ScenarioFilter
import nl.vintik.examspector.eval.selection.ScenarioRef
import nl.vintik.examspector.eval.store.StoreSnapshotPortFactory
import nl.vintik.examspector.eval.verdict.ScenarioOutcome
import nl.vintik.examspector.eval.verdict.ScenarioOutcomeEvaluator
import nl.vintik.examspector.eval.verdict.toOutcomeInput
import java.time.Instant
import java.util.ServiceLoader
import kotlin.test.fail

/**
 * Runs one remote suite end to end: plan, submit and collect each repeat, evaluate, report. Shared by the
 * `evalAgent` (full-flow), `evalAdversarial` and `evalModelComparison` tests. Callers must have passed [SuiteGate] first.
 *
 * - **Sequential.** One inspection at a time, so the Gateway's policy metrics for a time window belong to one run.
 * - **Fresh sessions** for every independent scenario (the server generates them); a shared-session group runs as
 *   one ordered conversation through [SubmitAndCollect.runSharedSession].
 * - **Evidence first.** The report is written before any assertion, so a failing run keeps its evidence.
 */
internal class SuiteRun(private val env: Map<String, String>, private val runIdPrefix: String) {

    data class Result(val outcomes: List<ScenarioOutcome>, val report: WrittenReport, val runId: String)

    fun execute(filter: (ScenarioRef) -> Boolean, agentModelIds: List<String> = emptyList()): Result {
        val loaded = ScenarioFixtureLoader.loadAll()
        if (loaded.problems.isNotEmpty()) fail("scenario fixtures have ${loaded.problems.size} problem(s); fix them before any run. Nothing was called.")
        val refs = loaded.scenarios.map(::ScenarioRef).filter(filter)
        if (refs.isEmpty()) fail("No scenario matches the selection. Nothing was called.")
        val plan = RunPlan.build(refs, ScenarioFilter(), RepeatPolicy.fromEnvironment(env).getOrThrow())

        val ledger = CostLedger(PromptEvalSupport.priceRates(env))
        val collector = SubmitAndCollect(
            load<InspectionClientPortFactory>().create(),
            load<SpanCollectorPortFactory>().create(),
            OnDemandEvaluation(load<OnDemandEvaluateGatewayFactory>().create(), ledger),
            PollPolicy(),
            storeSnapshots = ServiceLoader.load(StoreSnapshotPortFactory::class.java).firstOrNull()?.create(),
        )
        val deployedIds = EvaluatorIdMap.parse(env[EvaluatorIdMap.VARIABLE]).getOrThrow()
        val evaluators = PillarEvaluatorCatalog.custom.map { EvaluatorSpec(deployedIds.getValue(it.id), EvaluationLevel.SESSION, scenarioReference = true) }
        val runId = "$runIdPrefix-${Instant.now().toString().replace(":", "")}"

        val runs = mutableListOf<CollectedRun>()
        val latencies = mutableListOf<Long>()
        runBlocking {
            RunPlan.sessions(plan).values.forEach { entries ->
                val submissions = entries.map { Submission(runId, it.scenario.scenario, it.repeat) }
                val collected = if (entries.size > 1) collector.runSharedSession(submissions, evaluators)
                else listOf(collector.run(submissions.single(), evaluators))
                collected.forEach { run ->
                    ledger.recordAgentRun(run)?.latencyMillis?.let(latencies::add)
                    runs += run.copy(evaluations = EvaluatorIdMap.canonicalise(run.evaluations))
                }
            }
        }

        val cost = ledger.report()
        val outcomes = runs.groupBy { it.submission.scenario.id }.map { (_, repeats) ->
            val scenario = repeats.first().submission.scenario
            val expected = plan.count { it.scenario.id == scenario.id }
            ScenarioOutcomeEvaluator.evaluate(scenario, repeats.map { it.toOutcomeInput(cost) }, expectedRepeats = expected)
        }
        val redaction = RedactionCheck(RedactionFingerprints().withScenarios(refs.map { it.scenario }))
        val root = ArtefactVersions.repoRoot()
        val document = ReportBuilder.build(
            ReportInput(
                runId = runId, generatedAt = Instant.now(), repeats = plan.maxOfOrNull { it.of } ?: 0, outcomes = outcomes, cost = cost,
                agentModelIds = agentModelIds, agentLatency = LatencyStats.of(latencies),
                harnessVersion = env["EVAL_HARNESS_VERSION"],
                policyVersion = root?.let(ArtefactVersions::policies), promptVersion = root?.let(ArtefactVersions::prompt),
                explanationRedaction = redaction,
            ),
        )
        val written = ReportWriter(redaction).write(document)
        println("$runIdPrefix report: ${written.markdown} ${written.json}")
        return Result(outcomes, written, runId)
    }

    private inline fun <reified T : Any> load(): T =
        ServiceLoader.load(T::class.java).firstOrNull()
            ?: fail("No ${T::class.simpleName} on the classpath: add the software/infra/aws/eval-aws module to the eval test runtime. Nothing was called.")
}
