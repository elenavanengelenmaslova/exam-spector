package nl.vintik.examspector.infra.aws.agenttools.tool

import kotlinx.serialization.Serializable
import nl.vintik.examspector.agent.application.decision.ToolName
import nl.vintik.examspector.agent.domain.model.QuestionDigest
import nl.vintik.examspector.domain.model.QuestionFormat
import nl.vintik.examspector.domain.model.QuestionOption
import nl.vintik.examspector.domain.model.QuestionUnderReview
import nl.vintik.examspector.domain.rule.QuestionStructure
import nl.vintik.examspector.domain.rule.StructuralValidation

/**
 * Tool input: the question to check. Every field is required except option explanations, so an absent
 * or mistyped field is an `INVALID_ARGUMENTS` failure and never reaches [QuestionStructure].
 */
@Serializable
data class ValidateQuestionStructureInput(
    val stem: String,
    val options: List<QuestionOption>,
    val format: QuestionFormat,
)

@Serializable
data class StructuralViolationDto(val code: String, val message: String)

/** [valid] is true exactly when [violations] is empty. [digest] is the Question_Digest of this call's own input. */
@Serializable
data class ValidateQuestionStructureOutput(
    val valid: Boolean,
    val violations: List<StructuralViolationDto>,
    val digest: QuestionDigest,
)

/**
 * `validate_question_structure`: exposes the inherited [QuestionStructure.validate] unchanged. No model
 * call, no store access. All violations are returned, not just the first (inherited behaviour).
 *
 * Violation messages may name a duplicated option id or text; they go back to the caller in the result
 * but are never logged.
 */
class ValidateQuestionStructureHandler :
    ToolHandler<ValidateQuestionStructureInput, ValidateQuestionStructureOutput>(
        toolName = ToolName.VALIDATE_QUESTION_STRUCTURE,
        input = ValidateQuestionStructureInput.serializer(),
        output = ValidateQuestionStructureOutput.serializer(),
    ) {
    override fun execute(args: ValidateQuestionStructureInput): ToolResponse<ValidateQuestionStructureOutput> {
        val question = QuestionUnderReview(stem = args.stem, options = args.options, format = args.format)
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
