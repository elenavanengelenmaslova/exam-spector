package nl.vintik.examspector.eval.calibration

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import nl.vintik.examspector.eval.EvalSuite
import nl.vintik.examspector.eval.RemoteEval
import nl.vintik.examspector.eval.cost.CostLedger
import nl.vintik.examspector.eval.judge.JudgeModelPolicy
import nl.vintik.examspector.eval.judge.JudgeRubricLoader
import nl.vintik.examspector.eval.prompt.PromptEvalSupport
import nl.vintik.examspector.eval.report.RedactionCheck
import nl.vintik.examspector.eval.report.RedactionFingerprints
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File
import java.util.ServiceLoader
import kotlin.test.fail

/**
 * One judge run over the fresh AI-exam set (CQ-37..CQ-44). REAL MODEL CALLS, REAL COST: one judge call per example.
 *
 * Runs only with `EVAL_JUDGE_CALIBRATION_ENABLED=true EVAL_CALIBRATION_SET=fresh-ai EVAL_RUBRIC=judge-rubric-v3` and
 * `--tests '*FreshAiCalibrationRemoteEval'`; with any other set it is skipped, so the v2 run is unaffected. Writes the
 * agreement report and `fresh-ai-judge-verdicts.json` (example ids and per-criterion judge labels only, no content) under
 * `build/reports/eval/`, so agreement can be recomputed against the owner's labels later without another judge call.
 */
@RemoteEval
@Tag(EvalSuite.JUDGE_CALIBRATION)
class FreshAiCalibrationRemoteEval {
    @Test
    fun `per-criterion judge agreement on the fresh AI-exam set, verdicts kept`() {
        val env = System.getenv()
        assumeTrue(env[CalibrationRunGate.SET_VARIABLE] == FreshAiCalibration.SET_NAME, "EVAL_CALIBRATION_SET is not fresh-ai")
        if (env[CalibrationRunGate.GATE_VARIABLE] != "true") fail("EVAL_JUDGE_CALIBRATION_ENABLED must be true. Nothing was called.")
        if (env[CalibrationRunGate.RUBRIC_VARIABLE] != "judge-rubric-v3") fail("EVAL_RUBRIC must be judge-rubric-v3 (frozen). Nothing was called.")
        val rubric = JudgeRubricLoader.load("v3").rubric
        val text = checkNotNull(javaClass.classLoader.getResourceAsStream(FreshAiCalibration.RESOURCE)).use { it.readBytes().decodeToString() }
        val set = CriterionCalibrationLoader.parse(text)
        if (set.problems.isNotEmpty()) fail("Fresh set has problems: ${set.problems.joinToString { "${it.where}: ${it.message}" }}. Nothing was called.")
        val factory = ServiceLoader.load(JudgePortFactory::class.java).firstOrNull()
            ?: fail("No JudgePortFactory on the classpath. Nothing was called.")
        val judge = factory.create()
        JudgeModelPolicy.require(judge.modelId)
        val ledger = CostLedger(PromptEvalSupport.priceRates(env))
        val cases = mutableListOf<CriterionAgreementCase>()
        val report = runBlocking {
            AgreementRunner(judge, rubric, ledger) { cases += it }.measure("Judge calibration per criterion: fresh AI-exam set", FreshAiCalibration.SET_NAME, set.examples)
        }
        val cost = ledger.report().judge
        val body = report.render() + "\nJudge cost (all calls of this run): ${PromptEvalSupport.money(cost.cost)} over ${cost.calls} calls\n"
        val checked = RedactionCheck(RedactionFingerprints().withCriterionCalibration(set.examples).withRubric(rubric)).assertRedacted(body)
        val verdicts = buildJsonObject {
            put("set", FreshAiCalibration.SET_NAME)
            put("rubric", rubric.version)
            put("judgeModelId", judge.modelId)
            put("examples", buildJsonArray {
                cases.forEach { c ->
                    add(buildJsonObject {
                        put("id", c.exampleId)
                        when (val j = c.judgement) {
                            is CriterionJudgement.Judged -> {
                                put("overall", j.overall.name)
                                putJsonObject("criteria") { j.criteria.forEach { (k, v) -> put(k, v.name) } }
                            }
                            is CriterionJudgement.Invalid -> put("invalid", j.reason.name)
                        }
                    })
                }
            })
        }
        val dir = File("build/reports/eval").apply { mkdirs() }
        dir.resolve("fresh-ai-judge-calibration.md").writeText(checked)
        dir.resolve("fresh-ai-judge-verdicts.json").writeText(Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), verdicts))
        println("fresh-ai judge run finished: ${cases.size} examples, judge cost ${PromptEvalSupport.money(cost.cost)} over ${cost.calls} calls")
    }
}
