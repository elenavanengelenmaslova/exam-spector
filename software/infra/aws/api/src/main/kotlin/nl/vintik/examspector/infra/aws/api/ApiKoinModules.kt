package nl.vintik.examspector.infra.aws.api

import nl.vintik.examspector.infra.aws.core.coreModule
import nl.vintik.examspector.infra.aws.review.reviewModule
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin

/**
 * SnapStart-safe Koin bootstrap. Idempotent: calling start twice (cold start + snapshot restore) is a
 * no-op after the first. Composes the core wiring with the review adapter wiring.
 */
object KoinBootstrap {
    fun init() {
        if (GlobalContext.getOrNull() == null) {
            startKoin {
                modules(coreModule, reviewModule)
            }
        }
    }
}
