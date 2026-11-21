package nl.vintik.examspector.infra.aws.agentorchestrator

import io.github.oshai.kotlinlogging.KotlinLogging
import org.crac.Context
import org.crac.Resource

private val logger = KotlinLogging.logger {}

/**
 * SnapStart priming hook for an orchestrator handler. It does not register itself: the handler's own `init`
 * block registers it with the CRaC global context, so a real construction site exists.
 *
 * [warmUp] must capture no per-request state (no clock, randomness, credentials or caller data) and must not
 * call the harness, DynamoDB or Lambda. [handlerName] is a fixed label, so the hook's own log line is
 * content-free and a deployed version publish can be checked for it.
 */
internal class InspectionPriming(
    private val handlerName: String,
    private val warmUp: () -> Unit,
) : Resource {
    override fun beforeCheckpoint(context: Context<out Resource>) {
        warmUp()
        logger.info { "SnapStart priming complete handler=$handlerName" }
    }

    override fun afterRestore(context: Context<out Resource>) {
        // No-op: the snapshot already holds the initialised scaffolding.
    }
}
