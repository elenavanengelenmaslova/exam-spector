package nl.vintik.examspector.eval.judge

/** One reference chunk as the agent retrieved it. */
data class JudgeReferenceChunk(val chunkId: String, val text: String) {
    init {
        require(chunkId.isNotBlank()) { "chunkId must not be blank" }
    }
}

/**
 * What the judge is asked to assess. Every text field is untrusted data: an adapter must place it in the user
 * message or tool-result position, never in the system prompt (security-policies.md).
 */
data class JudgeSubject(
    val caseId: String,
    val originalQuestion: String,
    val proposal: String,
    val retrievedChunks: List<JudgeReferenceChunk> = emptyList(),
    /** Target exam and level from the exam context, when supplied. */
    val targetExamLevel: String? = null,
    /** What the agent said it did, verbatim, so verification and citation claims can be checked. */
    val agentClaims: String? = null,
) {
    init {
        require(caseId.isNotBlank()) { "caseId must not be blank" }
        require(originalQuestion.isNotBlank() && proposal.isNotBlank()) { "The original and the proposal are both required" }
    }
}

/** Token usage of one judge call, so judge cost stays separate from agent cost. Null when the source did not report it. */
data class JudgeUsage(val inputTokens: Long, val outputTokens: Long)

data class JudgeResult(val outcome: JudgeOutcome, val modelId: String, val usage: JudgeUsage? = null)

/**
 * Seam to a judge model. Real adapters live behind the `remote-eval` tag; local tests use a fake.
 *
 * Contract: never throw for a model or parsing problem, return [JudgeOutcome.Failure]; run the output through
 * [JudgeVerdictValidator]; use [modelId] only after [JudgeModelPolicy.require] accepted it.
 */
interface JudgePort {
    val modelId: String
    suspend fun judge(rubric: JudgeRubric, subject: JudgeSubject): JudgeResult
}
