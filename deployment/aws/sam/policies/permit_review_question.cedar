permit(
  principal == AgentCore::IamEntity::"arn:aws:sts::${AWS::AccountId}:assumed-role/examspector-harness-role",
  action == AgentCore::Action::"review-question___review_question",
  resource == AgentCore::Gateway::"${ToolGateway.GatewayArn}"
);
