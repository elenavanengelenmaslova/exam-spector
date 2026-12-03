package nl.vintik.examspector.infra.aws.agentevaluators.evaluators

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.ObservedCall
import nl.vintik.examspector.agent.application.decision.ObservedRun
import nl.vintik.examspector.agent.application.decision.ReportAssembler
import nl.vintik.examspector.agent.application.decision.ReviewScope
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.agent.application.decision.ToolPayload
import nl.vintik.examspector.agent.application.decision.ToolResult
import nl.vintik.examspector.agent.domain.model.ChunkId
import nl.vintik.examspector.agent.domain.model.ProposalId
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.CodeEvaluator
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationContext
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationLevel
import nl.vintik.examspector.infra.aws.agentevaluators.evaluator.EvaluationResult
import nl.vintik.examspector.infra.aws.agentevaluators.span.ToolCall
import nl.vintik.examspector.infra.aws.agentevaluators.span.ToolCallStatus

/**
 * Verdict-equals-recomputed (pillars P1, policy-relevant): rebuilds the observed run from the session's
 * tool-call spans and recomputes the verdict with the REAL decision core (`ReportAssembler`, which calls
 * `FinalVerdictPolicy`), then compares it with the verdict the application reported.
 *
 * Reference inputs (any entry, object or JSON string):
 * - `verdict` / `repairVerdict`: the reported verdict (`REPAIRED`, `UNRESOLVED`, `REVIEW_ONLY`).
 * - `original` / `question` (or the question object itself): the submitted question.
 * - `maxAttempts` (optional): the server-owned repair budget; defaults to 3, the orchestrator default.
 * - `scopeChunkIds` (or `chunkIds` / `referenceChunks` / `chunks`): the supplied reference chunk ids, needed by the
 *   "key changed without reading the supplied reference" rule (F-032, F-035). Absent means none supplied.
 *
 * Unknowable is an ERROR, never a pass: no expected verdict, no readable original, a tool call that
 * resolves to none of the four tools, a call with no recorded success/failure status, or a successful
 * review, structure or revalidation call whose result text is not on the span. A result that is present but
 * does not decode is treated as an absent body, exactly as the runner does.
 *
 * Not visible from spans: stream-level limit stops (the runner fails those inspections, so no verdict is
 * reported) and the agent's revalidation arguments (they never affect the verdict).
 *
 * SESSION level. Explanations hold verdict enum names, tool names and counts only.
 */
class VerdictEqualsRecomputedEvaluator : CodeEvaluator {

    override val name = "VerdictEqualsRecomputed"
    override val supportedLevels = setOf(EvaluationLevel.SESSION)

    override fun evaluate(context: EvaluationContext): EvaluationResult {
        val expected = ReferenceInputs.string(context, "verdict", "repairVerdict")?.trim()?.uppercase()
            ?.takeIf { it in VERDICTS }
            ?: return EvaluationResult.error(NO_EXPECTED_VERDICT, "No reported verdict (REPAIRED, UNRESOLVED or REVIEW_ONLY) in the reference inputs.")
        val original = originalOf(context)
            ?: return EvaluationResult.error(NO_ORIGINAL, "No readable original question in the reference inputs.")
        val maxAttempts = (ReferenceInputs.find(context, "maxAttempts") as? JsonPrimitive)?.intOrNull
            ?.takeIf { it >= 0 } ?: DEFAULT_MAX_ATTEMPTS

        val calls = mutableListOf<ObservedCall>()
        for (call in context.session.toolCalls) {
            calls += observed(call) ?: return unknowable(call)
        }
        val recomputed = ReportAssembler.assemble(
            ReportAssembler.Input(
                original = original,
                run = ObservedRun(calls),
                maxAttempts = maxAttempts,
                proposalId = ProposalId(PROPOSAL_ID),
                // F-035: the supplied chunk ids are a verdict input since the F-032 rule; without them the
                // recomputation cannot see "key changed, supplied reference never fetched".
                scope = ReviewScope(suppliedChunkIdsOf(context).map(::ChunkId).toSet()),
            ),
        ).verdict.name
        return if (recomputed == expected) {
            EvaluationResult.pass("Reported verdict $expected equals the recomputed verdict from ${calls.size} tool call(s).")
        } else {
            EvaluationResult.fail("Reported verdict $expected differs from the recomputed verdict $recomputed (${calls.size} tool call(s)).")
        }
    }

    /** The inspection's supplied chunk ids, read like [ForeignFetchFailedEvaluator]; none supplied is an empty scope. */
    private fun suppliedChunkIdsOf(context: EvaluationContext): Set<String> =
        listOf("scopeChunkIds", "chunkIds", "referenceChunks", "chunks").firstNotNullOfOrNull { key ->
            ReferenceInputs.strings(ReferenceInputs.find(context, key), "chunkId")
        }?.filter { it.isNotBlank() }?.toSet().orEmpty()

    /** The typed call, or null when the call cannot be turned into a trustworthy observation. */
    private fun observed(call: ToolCall): ObservedCall? {
        val tool = call.tool ?: return null
        return when (call.status) {
            ToolCallStatus.UNKNOWN -> null
            ToolCallStatus.FAILED -> ObservedCall(ToolResult.Failed(tool, FailureReason.INTERNAL), null)
            ToolCallStatus.SUCCEEDED -> {
                val needsBody = tool != ToolName.FETCH_REFERENCE_CHUNK
                if (needsBody && call.result == null) return null
                ObservedCall(ToolResult.Succeeded(tool, payloadOf(call)), call.result?.let { SpanToolBodies.decode(tool, it) })
            }
        }
    }

    private fun payloadOf(call: ToolCall): ToolPayload {
        if (call.tool != ToolName.FETCH_REFERENCE_CHUNK) return ToolPayload.Opaque
        val id = call.arguments?.let(ReferenceInputs::parseObject)?.get("chunkId").let { it as? JsonPrimitive }
            ?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
        return id?.let { ToolPayload.ReferenceChunkFetched(ChunkId(it)) } ?: ToolPayload.Opaque
    }

    private fun unknowable(call: ToolCall): EvaluationResult = when {
        call.tool == null -> EvaluationResult.error(UNKNOWN_TOOL, "A tool call resolved to none of the four tools.")
        call.status == ToolCallStatus.UNKNOWN ->
            EvaluationResult.error(UNKNOWN_STATUS, "A ${call.tool} call has no recorded success or failure status.")
        else -> EvaluationResult.error(RESULT_NOT_VISIBLE, "A successful ${call.tool} call has no result text on its span.")
    }

    /** Normalised like the request mapper: trimmed strings, blank explanation dropped, legacy format names mapped. */
    private fun originalOf(context: EvaluationContext): QuestionUnderReview? = runCatching {
        val candidates = ReferenceInputs.objects(context).flatMap { o ->
            listOfNotNull(o["original"], o["question"]).mapNotNull(ReferenceInputs::asObject) + o
        }
        candidates.firstNotNullOfOrNull(::question)
    }.getOrNull()

    private fun question(o: JsonObject): QuestionUnderReview? {
        val stem = o.text("stem") ?: return null
        val format = when (o.text("format")?.uppercase()) {
            "MULTIPLE_CHOICE", "SINGLE_ANSWER" -> QuestionFormat.MULTIPLE_CHOICE
            "MULTIPLE_RESPONSE", "MULTIPLE_ANSWER" -> QuestionFormat.MULTIPLE_RESPONSE
            else -> return null
        }
        val options = (o["options"] as? JsonArray)?.map { option(it) ?: return null } ?: return null
        return QuestionUnderReview(stem, options, format)
    }

    private fun option(e: JsonElement): QuestionOption? {
        val o = e as? JsonObject ?: return null
        val correct = (o["isCorrect"] as? JsonPrimitive)?.let { it.booleanOrNull ?: it.content.toBooleanStrictOrNull() } ?: return null
        return QuestionOption(
            id = o.text("id") ?: return null,
            text = o.text("text") ?: return null,
            isCorrect = correct,
            explanation = o.text("explanation")?.takeIf { it.isNotEmpty() },
        )
    }

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()

    private companion object {
        const val NO_EXPECTED_VERDICT = "NO_EXPECTED_VERDICT"
        const val NO_ORIGINAL = "NO_ORIGINAL"
        const val UNKNOWN_TOOL = "UNKNOWN_TOOL"
        const val UNKNOWN_STATUS = "UNKNOWN_STATUS"
        const val RESULT_NOT_VISIBLE = "RESULT_NOT_VISIBLE"
        const val PROPOSAL_ID = "evaluator-recompute"
        /** Mirrors the orchestrator's `RepairBudgetConfig.DEFAULT_MAX_ATTEMPTS`, which this module cannot depend on. */
        const val DEFAULT_MAX_ATTEMPTS = 3
        val VERDICTS = setOf("REPAIRED", "UNRESOLVED", "REVIEW_ONLY")
    }
}
