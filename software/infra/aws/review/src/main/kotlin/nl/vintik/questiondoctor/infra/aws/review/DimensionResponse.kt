package nl.vintik.questiondoctor.infra.aws.review

import kotlinx.serialization.Serializable

/**
 * Internal wire model for a single dimension's raw Bedrock JSON output.
 *
 * This is the shape the model is instructed to emit (see the shared `Output_Schema` prompt fragment).
 * It is deliberately permissive — every enum-like field is carried as a [String] and validated by
 * [OutputSchemaValidator] before being mapped onto the domain
 * [nl.vintik.questiondoctor.domain.model.Assessment]. Keeping the wire model lenient lets the
 * validator reject malformed output with a specific reason (which feeds bounded self-correction)
 * rather than failing to deserialize.
 */
@Serializable
internal data class DimensionResponse(
    val dimension: String,
    val verdict: String,
    val explanation: String,
    val suggestions: List<String> = emptyList(),
    val evidenceBasis: String,
    val confidence: Double? = null,
    val depthOfKnowledge: String? = null,
)
