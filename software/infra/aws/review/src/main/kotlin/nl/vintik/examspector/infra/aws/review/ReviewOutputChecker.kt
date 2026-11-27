package nl.vintik.examspector.infra.aws.review

import nl.vintik.examspector.domain.model.Assessment
import nl.vintik.examspector.domain.model.ReviewDimension

/**
 * Public, content-free facade over the internal [OutputSchemaValidator], so the eval module can apply
 * exactly the production schema check to a model response without the validator itself being exposed.
 */
class ReviewOutputChecker(maxOutputChars: Int) {

    sealed interface Outcome {
        data class Valid(val assessment: Assessment) : Outcome

        data class Invalid(val reason: String) : Outcome
    }

    private val validator = OutputSchemaValidator(maxOutputChars)

    fun check(dimension: ReviewDimension, rawText: String): Outcome =
        when (val result = validator.validate(dimension, rawText)) {
            is SchemaResult.Ok -> Outcome.Valid(result.assessment)
            is SchemaResult.Invalid -> Outcome.Invalid(result.reason)
        }
}
