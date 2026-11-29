forbid(
  principal == AgentCore::IamEntity::"arn:aws:sts::${AWS::AccountId}:assumed-role/examspector-harness-role",
  action == AgentCore::Action::"validate___validate_question_structure",
  resource == AgentCore::Gateway::"${ToolGateway.GatewayArn}"
) when {
  context.input.inspectionId like "*#*" || context.input.inspectionId like "*/*" ||
  context.input.inspectionId like "* *" || context.input.inspectionId like "*:*" ||
  context.input.inspectionId like "*.*"
};
