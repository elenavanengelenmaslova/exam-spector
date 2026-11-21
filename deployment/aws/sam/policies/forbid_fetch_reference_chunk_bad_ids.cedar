forbid(
  principal,
  action == AgentCore::Action::"fetch-reference-chunk___fetch_reference_chunk",
  resource == AgentCore::Gateway::"${ToolGateway.GatewayArn}"
) when {
  context.input.chunkId like "*#*" || context.input.chunkId like "*/*" ||
  context.input.chunkId like "* *" || context.input.chunkId like "*:*" ||
  context.input.inspectionId like "*#*" || context.input.inspectionId like "*/*" ||
  context.input.inspectionId like "* *" || context.input.inspectionId like "*:*" ||
  context.input.inspectionId like "*.*"
};
