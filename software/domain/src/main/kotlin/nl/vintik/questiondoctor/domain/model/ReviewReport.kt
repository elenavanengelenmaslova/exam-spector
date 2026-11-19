package nl.vintik.questiondoctor.domain.model

import kotlinx.serialization.Serializable

/**
 * The full review result: one independent [Assessment] per applicable dimension.
 *
 * Assessments are kept independent — a question may be factually correct yet too easy, off-style, or
 * poorly aligned to the stated objective. No dimension's verdict silently drives another's.
 */
@Serializable
data class ReviewReport(
    val assessments: List<Assessment>,
) {
    /** Convenience lookup for a single dimension's assessment, if present. */
    fun assessment(dimension: ReviewDimension): Assessment? =
        assessments.firstOrNull { it.dimension == dimension }
}

/**
 * One dimension's independent result.
 *
 * Honesty invariant (see product steering): an assessment whose [evidenceBasis] is
 * [EvidenceBasis.INSUFFICIENT_BASIS] must not carry high confidence. [confidence], when present, is a
 * model-estimated 0.0..1.0 value and is only meaningful for model-knowledge / supplied-guideline bases.
 */
@Serializable
data class Assessment(
    val dimension: ReviewDimension,
    val verdict: Verdict,
    val explanation: String,
    val suggestions: List<Suggestion> = emptyList(),
    val evidenceBasis: EvidenceBasis,
    val confidence: Double? = null,
    /** Model-judged depth of knowledge; only set for the DIFFICULTY_APPROPRIATENESS dimension. */
    val depthOfKnowledge: DepthOfKnowledge? = null,
) {
    init {
        require(confidence == null || confidence in 0.0..1.0) {
            "confidence must be within 0.0..1.0 when present, was $confidence"
        }
        require(!(evidenceBasis == EvidenceBasis.INSUFFICIENT_BASIS && (confidence ?: 0.0) > HIGH_CONFIDENCE)) {
            "an INSUFFICIENT_BASIS assessment must not carry high confidence"
        }
    }

    companion object {
        const val HIGH_CONFIDENCE: Double = 0.5
    }
}

/** The seven review dimensions. The first five always run; the last two run only when context supplies them. */
@Serializable
enum class ReviewDimension {
    FACTUAL_CORRECTNESS,
    CLARITY_AND_AMBIGUITY,
    ANSWER_AND_DISTRACTOR_QUALITY,
    DIFFICULTY_APPROPRIATENESS,
    EXAM_STYLE_ALIGNMENT,
    LEARNING_OBJECTIVE_ALIGNMENT,
    REFERENCE_MATERIAL_SUPPORT,
}

/**
 * Per-dimension outcome. Difficulty uses the TOO_EASY / APPROPRIATE / TOO_DIFFICULT variants; the
 * quality dimensions use PASS / CONCERNS / FAIL. INSUFFICIENT_BASIS is the fail-safe when the review
 * cannot be made.
 */
@Serializable
enum class Verdict {
    PASS,
    CONCERNS,
    FAIL,
    TOO_EASY,
    APPROPRIATE,
    TOO_DIFFICULT,
    INSUFFICIENT_BASIS,
}

/**
 * Where a judgment came from. Lets consumers tell assessments verified against supplied guidelines from
 * model-knowledge ones, and mark fail-safe cases.
 */
@Serializable
enum class EvidenceBasis {
    /** Assessed against supplied examination guidelines / reference material. */
    SUPPLIED_GUIDELINES,

    /** Model judgment based on the model's own knowledge of the exam — NOT an empirical measurement. */
    MODEL_KNOWLEDGE,

    /** Not enough basis to judge; a fail-safe, low/empty-confidence verdict. */
    INSUFFICIENT_BASIS,
}

/** An actionable improvement suggestion. */
@Serializable
data class Suggestion(
    val message: String,
)
