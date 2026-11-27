package nl.vintik.examspector.infra.aws.evalaws.ondemand

import aws.sdk.kotlin.services.bedrockagentcore.BedrockAgentCoreClient
import nl.vintik.examspector.eval.ondemand.OnDemandEvaluateGateway
import nl.vintik.examspector.eval.ondemand.OnDemandEvaluateGatewayFactory

/**
 * ServiceLoader entry for the gated remote eval. Credentials and region come from the developer's
 * shell (default region eu-west-1); nothing is read from or written to AWS config. The client is
 * created only when [create] is called, i.e. only by a remote eval that is already past its env gate.
 */
class AgentCoreOnDemandGatewayFactory : OnDemandEvaluateGatewayFactory {
    override fun create(): OnDemandEvaluateGateway = AgentCoreOnDemandGateway(
        BedrockAgentCoreClient { region = System.getenv("AWS_REGION") ?: System.getenv("AWS_DEFAULT_REGION") ?: "eu-west-1" },
    )
}
