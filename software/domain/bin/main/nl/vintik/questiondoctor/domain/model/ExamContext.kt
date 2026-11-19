package nl.vintik.questiondoctor.domain.model

import kotlinx.serialization.Serializable

/**
 * Optional target-exam context. Any field may be null. When the whole object is null, QuestionDoctor
 * still runs the five general quality dimensions and omits objective-alignment and reference-support.
 */
@Serializable
data class ExamContext(
    /** e.g. "AWS Certified AI Practitioner". */
    val examName: String? = null,
    /** e.g. "AIF-C01". */
    val examCode: String? = null,
    val targetDifficulty: DifficultyLevel? = null,
    /** Exam domain, skill, or learning objective. */
    val objective: String? = null,
    /** Expected question style or examination guidelines, free text. */
    val styleGuidelines: String? = null,
    /** Supporting documentation, reference examples, or assessment rubrics. */
    val referenceMaterial: List<String> = emptyList(),
) {
    /** True when a domain/skill/objective is supplied, enabling the objective-alignment dimension. */
    val hasObjective: Boolean get() = !objective.isNullOrBlank()

    /** True when reference material is supplied, enabling the reference-support dimension. */
    val hasReferenceMaterial: Boolean get() = referenceMaterial.isNotEmpty()
}

/** Target difficulty level of the intended exam. */
@Serializable
enum class DifficultyLevel {
    FOUNDATIONAL,
    ASSOCIATE,
    PROFESSIONAL,
    EXPERT,
}

/** Depth of knowledge a question demands to answer correctly. */
@Serializable
enum class DepthOfKnowledge {
    RECALL,
    UNDERSTANDING,
    APPLICATION,
    ANALYSIS,
}
