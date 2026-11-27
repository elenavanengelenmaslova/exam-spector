package nl.vintik.examspector.infra.aws.agenttools.tool

import nl.vintik.examspector.agent.application.decision.FailureReason

/**
 * What a tool returns to the AgentCore Gateway: either a typed payload or a content-free failure.
 *
 * A failure carries only a [FailureReason] — never exception text, never caller content (Req 7.4, 7.5).
 */
sealed interface ToolResponse<out O : Any> {
    data class Succeeded<out O : Any>(val data: O) : ToolResponse<O>

    data class Failed(val reason: FailureReason) : ToolResponse<Nothing>

    companion object {
        fun failed(reason: FailureReason): ToolResponse<Nothing> = Failed(reason)
    }
}
