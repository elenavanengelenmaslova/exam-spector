package nl.vintik.examspector.eval.calibration

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import nl.vintik.examspector.eval.judge.JudgeCriterionLabel
import nl.vintik.examspector.eval.judge.JudgeCriterionResult
import nl.vintik.examspector.eval.judge.JudgeFailureReason
import nl.vintik.examspector.eval.judge.JudgeModelPolicy
import nl.vintik.examspector.eval.judge.JudgeOutcome
import nl.vintik.examspector.eval.judge.JudgePort
import nl.vintik.examspector.eval.judge.JudgeResult
import nl.vintik.examspector.eval.judge.JudgeRubric
import nl.vintik.examspector.eval.judge.JudgeRubricLoader
import nl.vintik.examspector.eval.judge.JudgeSubject
import nl.vintik.examspector.eval.judge.JudgeUsage
import nl.vintik.examspector.eval.judge.JudgeVerdict

/** Synthetic schema-2 examples with placeholder content. No real question, no model, no AWS. */
internal object CriterionFixtures {
    val v2: JudgeRubric = JudgeRubricLoader.load("v2").rubric
    val v3: JudgeRubric = JudgeRubricLoader.load("v3").rubric
    val criterionIds: List<String> = v3.criteria.map { it.id }
    const val AMR = "ANSWER_MATCHES_REFERENCE"
    const val RUN = "calq-20261128T184656Z"

    fun request(chunks: List<Pair<String, String>> = emptyList()): JsonObject = buildJsonObject {
        put("stem", "Placeholder stem: which placeholder service fits the placeholder scenario?")
        putJsonArray("options") {
            addJsonObject { put("id", "a"); put("text", "Placeholder option alpha"); put("isCorrect", true) }
            addJsonObject { put("id", "b"); put("text", "Placeholder option bravo"); put("isCorrect", false) }
        }
        put("format", "SINGLE_ANSWER")
        if (chunks.isNotEmpty()) {
            putJsonArray("referenceChunks") { chunks.forEach { (id, text) -> addJsonObject { put("chunkId", id); put("text", text) } } }
        }
    }

    fun response(verdict: String = "REVIEW_ONLY", status: String = "COMPLETED"): JsonObject = buildJsonObject {
        put("inspectionId", "placeholderInspectionId00000001")
        put("status", status)
        putJsonObject("report") {
            put("verdict", verdict)
            put("attempts", 0)
        }
    }

    val draft = LabelProvenance(LabelDraftedBy.ASSISTANT, reviewed = false, reviewedBy = null, changedByReviewer = false, changedCriteria = emptyList())

    fun owner(changed: List<String> = emptyList()) =
        LabelProvenance(LabelDraftedBy.ASSISTANT, reviewed = true, reviewedBy = LabelProvenance.OWNER, changedByReviewer = changed.isNotEmpty(), changedCriteria = changed)

    /**
     * An example that validates under v3. Every criterion is [base] unless overridden; ANSWER_MATCHES_REFERENCE
     * follows the v3 facts rule (NA without chunks, BORDERLINE when supplied but not retrieved) unless overridden.
     */
    fun example(
        id: String,
        question: String = "CQ-$id",
        run: String = RUN,
        chunks: List<Pair<String, String>> = emptyList(),
        retrieved: List<String> = emptyList(),
        base: JudgeCriterionLabel = JudgeCriterionLabel.PASS,
        overrides: Map<String, JudgeCriterionLabel> = emptyMap(),
        provenance: LabelProvenance = draft,
        verdict: String = "REVIEW_ONLY",
    ): CriterionCalibrationExample {
        val amr = when {
            chunks.isEmpty() -> JudgeCriterionLabel.NOT_APPLICABLE
            retrieved.isEmpty() -> JudgeCriterionLabel.BORDERLINE
            else -> base
        }
        val labels = criterionIds.associateWith { if (it == AMR) amr else base } + overrides
        return CriterionCalibrationExample(
            id = id,
            sourceQuestionId = question,
            source = "$run/$question",
            request = request(chunks),
            response = response(verdict),
            suppliedChunkIds = chunks.map { it.first },
            retrievedChunks = retrieved.map { rid -> RetrievedChunk(rid, chunks.first { it.first == rid }.second) },
            criterionLabels = labels.mapValues { CriterionLabelEntry(it.value, "Placeholder reason for ${it.key}.") },
            provenance = provenance,
        )
    }

    fun labels(base: JudgeCriterionLabel = JudgeCriterionLabel.PASS, vararg overrides: Pair<String, JudgeCriterionLabel>) =
        criterionIds.associateWith { base } + overrides

    fun file(examples: List<CriterionCalibrationExample>) = CriterionCalibrationFile(2, "test", v3.version, examples)
}

/**
 * Fake judge: answers per (rubric version, example id) with labels per criterion; null is an invalid output. Like a
 * real model it may return NOT_APPLICABLE where a rubric forbids it: the runner must re-validate.
 */
internal class FakeCriterionJudge(
    private val answer: (String, String) -> Map<String, JudgeCriterionLabel>?,
) : JudgePort {
    override val modelId = JudgeModelPolicy.DEFAULT_JUDGE_MODEL_ID
    val seen = mutableListOf<Pair<String, String>>()
    val subjects = mutableListOf<JudgeSubject>()

    override suspend fun judge(rubric: JudgeRubric, subject: JudgeSubject): JudgeResult {
        seen += rubric.version to subject.caseId
        subjects += subject
        val labels = answer(rubric.version, subject.caseId)
            ?: return JudgeResult(JudgeOutcome.Failure(JudgeFailureReason.UNPARSEABLE_OUTPUT, "bad"), modelId)
        val results = rubric.criteria.map { JudgeCriterionResult(it.id, labels.getValue(it.id), "because") }
        val verdict = JudgeVerdict(rubric.version, JudgeVerdict.aggregate(results), "because", results)
        return JudgeResult(JudgeOutcome.Verdict(verdict), modelId, JudgeUsage(10, 5))
    }
}
