package nl.vintik.examspector.infra.aws.agenttools.runtime

import nl.vintik.examspector.infra.aws.core.coreModule
import nl.vintik.examspector.infra.aws.review.reviewModule
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.Koin

/** SnapStart-safe, idempotent Koin bootstrap reusing the inherited core and review wiring. */
internal object ToolKoinBootstrap {
    fun init(): Koin {
        if (GlobalContext.getOrNull() == null) {
            startKoin { modules(coreModule, reviewModule) }
        }
        return GlobalContext.get()
    }
}
