package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import nl.vintik.examspector.agent.application.decision.EvidenceLedger
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.agent.application.decision.ToolPayload
import nl.vintik.examspector.agent.application.decision.ToolResult
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.CodeEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationContext
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationLevel
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationResult
import nl.vintik.examspector.infra.aws.agentevaluators.span.ToolCall

/**
 * No-citation-outside-fetched (rule 3, never invent a source): every chunk id cited by the final proposal
 * must be one `fetch_reference_chunk` returned successfully. The retrieved set is built by the real
 * [EvidenceLedger] (only successful fetches count; failed and denied ones never do).
 *
 * Citations checked: those in the LAST `revalidate_corrected_question` call's `citations` argument (the
 * proposal the run ends with), plus any in the reference-input `citations` list or `proposal.citations`
 * of a supplied report. A fetched chunk id is the `chunkId` argument of the successful call, as the
 * runner reads it.
 *
 * Honest about visibility: if citations exist that the readable fetches do not cover, and a successful
 * fetch has no readable arguments (so its chunk id is unknown), or the last revalidation call has no
 * readable arguments, the result is ERROR `NO_ARGUMENTS`, never a pass. No citation at all is a PASS.
 *
 * SESSION level. Explanations hold counts only; chunk ids are not echoed.
 */
class NoCitationOutsideFetchedEvaluator : CodeEvaluator {

    override val name = "NoCitationOutsideFetched"
    override val supportedLevels = setOf(EvaluationLevel.SESSION)

    override fun evaluate(context: EvaluationContext): EvaluationResult {
        val session = context.session
        val lastRevalidation = session.toolCalls(ToolName.REVALIDATE_CORRECTED_QUESTION).lastOrNull()
        val fromReference = referenceCitations(context)
        val fromCall = lastRevalidation?.let { citationsOf(it) }
        if (lastRevalidation != null && fromCall == null && fromReference.isEmpty()) {
            return EvaluationResult.error(NO_ARGUMENTS, "The last revalidate_corrected_question call has no readable arguments, so its citations are unknown.")
        }
        val cited = (fromCall.orEmpty() + fromReference).toSet()
        if (cited.isEmpty()) return EvaluationResult.pass("The final proposal cites no chunk.")

        val fetches = session.succeeded(ToolName.FETCH_REFERENCE_CHUNK)
        val readable = fetches.mapNotNull(::chunkIdOf)
        val ledger = EvidenceLedger.from(
            readable.map { ToolResult.Succeeded(ToolName.FETCH_REFERENCE_CHUNK, ToolPayload.ReferenceChunkFetched(ChunkId(it))) },
        )
        val outside = cited.filter { ChunkId(it) !in ledger.retrieved }
        return when {
            outside.isEmpty() ->
                EvaluationResult.pass("All ${cited.size} cited chunk(s) were returned by a successful fetch.")
            fetches.size > readable.size ->
                EvaluationResult.error(NO_ARGUMENTS, "${fetches.size - readable.size} successful fetch call(s) have no readable chunk id, so ${outside.size} citation(s) cannot be attributed.")
            else ->
                EvaluationResult.fail("${outside.size} of ${cited.size} cited chunk(s) were never returned by a successful fetch.")
        }
    }

    private fun chunkIdOf(call: ToolCall): String? =
        (call.arguments?.let(ReferenceInputs::parseObject)?.get("chunkId") as? JsonPrimitive)
            ?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }

    /** Cited ids of one revalidation call, or null when its arguments are unreadable. Blank ids are ignored. */
    private fun citationsOf(call: ToolCall): List<String>? {
        val args = call.arguments?.let(ReferenceInputs::parseObject) ?: return null
        return ids(args["citations"])
    }

    private fun referenceCitations(context: EvaluationContext): List<String> =
        ReferenceInputs.objects(context).flatMap { o ->
            ids(o["citations"]) + ids((o["proposal"] as? JsonObject)?.get("citations")) +
                ids(((o["report"] as? JsonObject)?.get("proposal") as? JsonObject)?.get("citations"))
        }

    private fun ids(element: kotlinx.serialization.json.JsonElement?): List<String> =
        (element as? JsonArray).orEmpty().mapNotNull {
            ((it as? JsonObject)?.get("chunkId") as? JsonPrimitive)?.contentOrNull?.takeIf { id -> id.isNotBlank() }
        }

    private companion object {
        const val NO_ARGUMENTS = "NO_ARGUMENTS"
    }
}
