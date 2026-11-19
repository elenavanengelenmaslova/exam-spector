package nl.vintik.questiondoctor.infra.aws.review

import nl.vintik.questiondoctor.domain.model.Assessment

/**
 * Outcome of validating a single dimension's raw Bedrock output against the output schema.
 *
 * Produced by [OutputSchemaValidator]. On [Ok] the raw [DimensionResponse] has been validated and
 * mapped to a domain [Assessment]; on [Invalid] the [reason] names the specific validation failure and
 * feeds the bounded self-correction loop (it is sent back to the model as feedback, never logged
 * verbatim).
 */
internal sealed interface SchemaResult {

    /** The output was valid and mapped to a domain [Assessment]. */
    data class Ok(val assessment: Assessment) : SchemaResult

    /** The output was rejected; [reason] names the specific failure for self-correction feedback. */
    data class Invalid(val reason: String) : SchemaResult
}
