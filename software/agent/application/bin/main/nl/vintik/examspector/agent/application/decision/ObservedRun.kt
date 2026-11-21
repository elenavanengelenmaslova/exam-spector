package nl.vintik.examspector.agent.application.decision

import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.ProposedQuestion
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.agent.domain.model.RevalidationResult
import nl.vintik.examspector.agent.domain.model.StructuralIssue
import nl.vintik.examspector.agent.domain.model.StructuralOutcome
import nl.vintik.examspector.application.usecase.ReviewOutcome
import nl.vintik.examspector.domain.rule.StructuralViolation

/**
 * The decoded body of one successful tool result, as observed in the Harness stream. Closed typed
 * fields only: no free-form map and no agent text (Req 18.7).
 */
sealed interface ObservedToolBody {
    /** The tool that produces this body. */
    val tool: ToolName

    /** `validate_question_structure`: the digest the tool computed from its own input, and its outcome. */
    data class Structure(val digest: QuestionDigest, val outcome: StructuralOutcome) : ObservedToolBody {
        override val tool get() = ToolName.VALIDATE_QUESTION_STRUCTURE
    }

    /** `review_question`: the digest the tool computed from its own input, and the review outcome. */
    data class Review(val digest: QuestionDigest, val outcome: ReviewOutcome) : ObservedToolBody {
        override val tool get() = ToolName.REVIEW_QUESTION
    }

    /** `fetch_reference_chunk`: only the id is kept; chunk text never enters the run. */
    data class Chunk(val chunkId: ChunkId) : ObservedToolBody {
        override val tool get() = ToolName.FETCH_REFERENCE_CHUNK
    }

    /** `revalidate_corrected_question`: the normalised proposal and the tool's own revalidation result. */
    data class Revalidation(val proposal: ProposedQuestion, val revalidation: RevalidationResult) : ObservedToolBody {
        override val tool get() = ToolName.REVALIDATE_CORRECTED_QUESTION
    }
}

/**
 * One observed tool call: its [result] and, for a success, the decoded [body]. A failed or denied call
 * has no body; a body must belong to the tool that produced it.
 */
data class ObservedCall(val result: ToolResult, val body: ObservedToolBody?) {
    init {
        require(body == null || (result is ToolResult.Succeeded && result.tool == body.tool)) {
            "A body is only allowed on a successful call of its own tool"
        }
    }
}

/**
 * Everything the runner observed in the stream, in order. Closing prose is never part of it.
 * Pure: no I/O.
 */
class ObservedRun(val calls: List<ObservedCall>) {

    val toolResults: List<ToolResult> = calls.map { it.result }

    /** Observed `revalidate_corrected_question` calls, failed ones included (Req 5.3, 5.4). */
    val attempts: Int = calls.count { it.result.tool == ToolName.REVALIDATE_CORRECTED_QUESTION }

    /** Chunk ids returned by successful fetches, distinct, in first-fetched order (Req 6.1). */
    val fetchedChunkIds: List<ChunkId> =
        calls.mapNotNull { (it.body as? ObservedToolBody.Chunk)?.chunkId }.distinct()

    /**
     * The Review_Outcome of the original question (Req 2.3 to 2.5): the first successful result whose
     * digest equals [digest], either a review or a structural rejection. A result for any other
     * digest, such as a proposal, is ignored. A valid structure result is not a review outcome.
     */
    fun reviewOutcomeFor(digest: QuestionDigest): ReviewOutcome? =
        calls.firstNotNullOfOrNull { outcomeOf(it.body, digest) }

    private fun outcomeOf(body: ObservedToolBody?, digest: QuestionDigest): ReviewOutcome? = when (body) {
        is ObservedToolBody.Review -> body.outcome.takeIf { body.digest == digest }
        is ObservedToolBody.Structure -> (body.outcome as? StructuralOutcome.Invalid)
            ?.takeIf { body.digest == digest }
            ?.let { rejected -> ReviewOutcome.StructurallyRejected(rejected.violations.map(::violation)) }
        else -> null
    }

    private fun violation(issue: StructuralIssue) =
        StructuralViolation(StructuralViolation.Code.valueOf(issue.code.name), issue.message)
}
