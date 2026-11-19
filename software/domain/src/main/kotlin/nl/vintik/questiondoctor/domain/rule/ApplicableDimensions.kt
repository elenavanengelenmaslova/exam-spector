package nl.vintik.questiondoctor.domain.rule

import nl.vintik.questiondoctor.domain.model.ExamContext
import nl.vintik.questiondoctor.domain.model.ReviewDimension

/**
 * Pure rule deciding which review dimensions apply to a submission.
 *
 * The five general dimensions always run. Learning-objective alignment runs only when the context
 * supplies an objective; reference-material support runs only when reference material is supplied.
 */
object ApplicableDimensions {

    /** Dimensions that always run, with or without exam context. */
    val GENERAL: List<ReviewDimension> = listOf(
        ReviewDimension.FACTUAL_CORRECTNESS,
        ReviewDimension.CLARITY_AND_AMBIGUITY,
        ReviewDimension.ANSWER_AND_DISTRACTOR_QUALITY,
        ReviewDimension.DIFFICULTY_APPROPRIATENESS,
        ReviewDimension.EXAM_STYLE_ALIGNMENT,
    )

    fun forContext(context: ExamContext?): List<ReviewDimension> = buildList {
        addAll(GENERAL)
        if (context?.hasObjective == true) add(ReviewDimension.LEARNING_OBJECTIVE_ALIGNMENT)
        if (context?.hasReferenceMaterial == true) add(ReviewDimension.REFERENCE_MATERIAL_SUPPORT)
    }
}
