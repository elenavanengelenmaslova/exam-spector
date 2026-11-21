package nl.vintik.examspector.infra.aws.agenttools.runtime

import io.github.oshai.kotlinlogging.KotlinLogging
import org.crac.Context
import org.crac.Resource

private val logger = KotlinLogging.logger {}

/**
 * SnapStart priming hook for a tool Lambda. [warmUp] must capture no per-request state: only
 * serializer and class initialisation, driven by a fixed synthetic input.
 *
 * [handlerName] is a fixed label, so the hook's own log line is content-free and a deployed version
 * publish can be checked for it (absence of the line means the hook is not wired).
 */
internal class ToolPriming(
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
