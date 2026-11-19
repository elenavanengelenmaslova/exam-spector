package nl.vintik.questiondoctor.infra.aws.core

import nl.vintik.questiondoctor.application.usecase.ReviewQuestionUseCase
import org.koin.core.module.Module
import org.koin.dsl.module

/**
 * Shared Koin wiring for the application layer. Infrastructure modules (review, api) contribute their
 * own modules that bind the ports this layer depends on (e.g. AiReviewPort).
 */
val coreModule: Module = module {
    single { ReviewQuestionUseCase(aiReview = get()) }
}
