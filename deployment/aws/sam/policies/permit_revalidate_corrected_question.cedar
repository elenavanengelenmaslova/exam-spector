permit(
  principal == AgentCore::IamEntity::"arn:aws:sts::${AWS::AccountId}:assumed-role/examspector-harness-role",
  action == AgentCore::Action::"revalidate-corrected-question___revalidate_corrected_question",
  resource == AgentCore::Gateway::"${ToolGateway.GatewayArn}"
);
