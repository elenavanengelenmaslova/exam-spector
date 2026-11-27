package nl.vintik.examspector.eval.comparison

import nl.vintik.examspector.eval.judge.JudgeModelPolicy

/** The validated task variable of a model comparison: the candidates and the judge that sits outside them. */
data class ModelCandidateSelection(val candidates: List<ModelCandidate>, val judgeModelId: String) {
    val modelIds: List<String> get() = candidates.map { it.modelId }
}

/**
 * Parses and validates the candidate-model list for `evalModelComparison` (task 9.2, pillar P6).
 *
 * The list is a comma-separated string in [CANDIDATES_ENV] (env var, or the Gradle property of the same name,
 * which the build passes through to the test JVM). Unset means [DEFAULT_CANDIDATE_MODEL_IDS].
 *
 * Rules, all enforced before any remote call: no blank entries, no duplicates, at least two candidates, only
 * approved non-Marketplace families, and a judge ([JudgeModelPolicy.JUDGE_MODEL_ENV], default
 * [JudgeModelPolicy.DEFAULT_JUDGE_MODEL_ID]) whose family is outside the compared families.
 *
 * Availability is NOT checked here and never assumed. Before an id goes into the list it must pass the
 * read-only checks in eu-west-1 (`aws bedrock get-foundation-model-availability --region eu-west-1 --model-id <id>`
 * must show AUTHORIZED / AVAILABLE; for an inference profile, `aws bedrock list-inference-profiles` must list it
 * ACTIVE), and the candidate must also be granted in IAM (see docs/testing.md, "Model comparison").
 *
 * Note: the default set spans both approved families (amazon, openai), so the default judge falls inside it and
 * validation rejects it with a clear message. Pick a candidate list within one family, or a judge from a family
 * outside the list (decision D8), to get a valid comparison.
 */
object ModelCandidates {
    const val CANDIDATES_ENV = "EVAL_COMPARISON_MODELS"

    /** The approved set from the tech steering: Nova Pro (inference profile) and gpt-oss-120b. */
    val DEFAULT_CANDIDATE_MODEL_IDS: List<String> =
        listOf(JudgeModelPolicy.DEFAULT_AGENT_MODEL_ID, JudgeModelPolicy.DEFAULT_JUDGE_MODEL_ID)

    fun fromEnvironment(env: Map<String, String?>): ModelCandidateSelection {
        val raw = env[CANDIDATES_ENV]
        val judge = env[JudgeModelPolicy.JUDGE_MODEL_ENV]?.trim()?.takeIf { it.isNotEmpty() }
            ?: JudgeModelPolicy.DEFAULT_JUDGE_MODEL_ID
        return parse(raw, judge)
    }

    /** [raw] null means unset (default list); an empty or blank string is an error, not a default. */
    fun parse(raw: String?, judgeModelId: String): ModelCandidateSelection {
        val ids = if (raw == null) DEFAULT_CANDIDATE_MODEL_IDS else split(raw)
        require(ids.isNotEmpty()) { "$CANDIDATES_ENV is empty; give at least two comma-separated model ids" }
        val duplicates = ids.groupBy { it.lowercase() }.filterValues { it.size > 1 }.keys
        require(duplicates.isEmpty()) { "$CANDIDATES_ENV lists duplicate models: $duplicates" }
        val candidates = ids.map { ModelCandidate(it) }
        require(candidates.size >= 2) { "A model comparison needs at least two candidates, got ${candidates.size}" }
        val judge = judgeModelId.trim()
        require(judge.isNotEmpty()) { "Judge model id must not be blank" }
        require(JudgeModelPolicy.isApproved(judge)) { "Judge model '$judge' is not from an approved family" }
        JudgeModelPolicy.requireOutsideComparedSet(judge, ids)
        return ModelCandidateSelection(candidates, judge)
    }

    private fun split(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        val parts = raw.split(',').map { it.trim() }
        require(parts.none { it.isEmpty() }) { "$CANDIDATES_ENV contains a blank entry: '$raw'" }
        return parts
    }
}
