forbid(
  principal == AgentCore::IamEntity::"arn:aws:sts::${AWS::AccountId}:assumed-role/examspector-harness-role",
  action == AgentCore::Action::"fetch___fetch_reference_chunk",
  resource == AgentCore::Gateway::"${ToolGateway.GatewayArn}"
) when {
  context.input.chunkId like "*#*" || context.input.chunkId like "*/*" ||
  context.input.chunkId like "* *" || context.input.chunkId like "*:*" ||
  context.input.inspectionId like "*#*" || context.input.inspectionId like "*/*" ||
  context.input.inspectionId like "* *" || context.input.inspectionId like "*:*" ||
  context.input.inspectionId like "*.*"
};
