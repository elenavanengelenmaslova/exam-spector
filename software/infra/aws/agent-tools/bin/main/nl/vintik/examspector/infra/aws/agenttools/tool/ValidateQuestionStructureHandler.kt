package nl.vintik.examspector.infra.aws.agenttools.tool

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import nl.vintik.examspector.agent.application.decision.FailureReason
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.agent.application.port.InspectionId
import nl.vintik.examspector.agent.application.port.OriginalQuestionPort
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.domain.rule.QuestionStructure
import nl.vintik.examspector.domain.rule.StructuralValidation

/**
 * Tool input: the inspection id only. The question checked is the stored, immutable original, so the
 * agent cannot substitute an edited copy (F-006). An absent or mistyped id is an `INVALID_ARGUMENTS` failure.
 */
@Serializable
data class ValidateQuestionStructureInput(
    val inspectionId: String,
)

@Serializable
data class StructuralViolationDto(val code: String, val message: String)

/** [valid] is true exactly when [violations] is empty. [digest] is the Question_Digest of the question checked. */
@Serializable
data class ValidateQuestionStructureOutput(
    val valid: Boolean,
    val violations: List<StructuralViolationDto>,
    val digest: QuestionDigest,
)

/**
 * `validate_question_structure`: loads the stored original through [OriginalQuestionPort] (one exact-key
 * read) and runs the inherited [QuestionStructure.validate] unchanged. No model call. All violations are
 * returned, not just the first (inherited behaviour).
 *
 * Violation messages may name a duplicated option id or text; they go back to the caller in the result
 * but are never logged.
 */
class ValidateQuestionStructureHandler(
    private val originals: OriginalQuestionPort,
) : ToolHandler<ValidateQuestionStructureInput, ValidateQuestionStructureOutput>(
    toolName = ToolName.VALIDATE_QUESTION_STRUCTURE,
    input = ValidateQuestionStructureInput.serializer(),
    output = ValidateQuestionStructureOutput.serializer(),
) {
    override fun execute(args: ValidateQuestionStructureInput): ToolResponse<ValidateQuestionStructureOutput> {
        if (!FetchReferenceChunkHandler.INSPECTION_ID_FORMAT.matches(args.inspectionId)) {
            return ToolResponse.failed(FailureReason.INVALID_ARGUMENTS)
        }
        val question = runBlocking { originals.original(InspectionId(args.inspectionId)) }
            ?: return ToolResponse.failed(FailureReason.NOT_FOUND)
        val digest = QuestionDigest.of(question)
        val output = when (val result = QuestionStructure.validate(question)) {
            StructuralValidation.Valid -> ValidateQuestionStructureOutput(valid = true, violations = emptyList(), digest = digest)
            is StructuralValidation.Invalid -> ValidateQuestionStructureOutput(
                valid = false,
                violations = result.violations.map { StructuralViolationDto(it.code.name, it.message) },
                digest = digest,
            )
        }
        return ToolResponse.Succeeded(output)
    }
}
