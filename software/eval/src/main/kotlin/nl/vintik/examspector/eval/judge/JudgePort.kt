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
    /** The agent's output. For a real-output example, the exact inspection response: verdict, review, and the proposal when there is one. */
    val proposal: String,
    /** Only the chunks the agent actually fetched in the session. */
    val retrievedChunks: List<JudgeReferenceChunk> = emptyList(),
    /** Target exam and level from the exam context, when supplied. */
    val targetExamLevel: String? = null,
    /** What the agent said it did, verbatim, so verification and citation claims can be checked. */
    val agentClaims: String? = null,
    /**
     * Ids of the chunks the caller supplied with the inspection, so the judge can tell "supplied" from "retrieved".
     * Null when unknown (the legacy examples); empty when nothing was supplied. Ids only: a supplied chunk that was
     * never retrieved is not evidence, so its text is not given to the judge.
     */
    val suppliedChunkIds: List<String>? = null,
) {
    init {
        require(caseId.isNotBlank()) { "caseId must not be blank" }
        require(originalQuestion.isNotBlank() && proposal.isNotBlank()) { "The original and the proposal are both required" }
        suppliedChunkIds?.let { supplied ->
            require(supplied.all { it.isNotBlank() } && supplied.toSet().size == supplied.size) { "Supplied chunk ids must be unique and non-blank" }
            require(retrievedChunks.all { it.chunkId in supplied }) { "A retrieved chunk must be one of the supplied chunks" }
        }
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
