# Implementation Plan

- [ ] 1. Switch the review API to AWS_IAM + MethodSettings throttling + REGIONAL
  - In `deployment/aws/sam/template.yaml`, rewrite the `QuestionDoctorApi` `Properties`: remove
    `Auth.ApiKeyRequired`, the `UsagePlan`, its `Throttle`, and its `Quota`.
  - Set `Auth.DefaultAuthorizer: AWS_IAM`, add `EndpointConfiguration.Type: REGIONAL`, and add
    stage-level `MethodSettings` (`HttpMethod: "*"`, `ResourcePath: "/*"`) with
    `ThrottlingRateLimit: !Ref ThrottleRateLimit` and `ThrottlingBurstLimit: !Ref ThrottleBurstLimit`.
  - Add `ThrottleRateLimit` (Type: Number, Default: 10, MinValue: 1) and `ThrottleBurstLimit`
    (Type: Number, Default: 20, MinValue: 1) to `Parameters`, keeping today's values as defaults.
  - Keep the four GatewayResponses (`MISSING_AUTHENTICATION_TOKEN`/`UNAUTHORIZED` 403,
    `REQUEST_TOO_LARGE` 413, `THROTTLED` 429) and the `ReviewFunction` `bedrock:InvokeModel` policy
    statement byte-for-byte unchanged.
  - Do not add an `AuthMode` parameter, any `Conditions`, or any API-key / usage-plan resource.
  - _Requirements: 1.1, 1.2, 1.3, 1.4, 2.1, 2.2, 3.1, 4.1, 4.2, 6.1_

- [ ] 2. Update the Outputs to describe IAM/SigV4
  - In `template.yaml` Outputs, change the `ReviewEndpoint` description from the `x-api-key` wording
    to IAM/SigV4: callers sign requests with AWS credentials and need `execute-api:Invoke` on the API
    ARN.
  - Leave `ApiBaseUrl` unchanged and confirm no API-key-id Output is present or added.
  - _Requirements: 5.1, 5.2_

- [ ] 3. Add the IAM/SigV4 post-deploy demo script
  - Create `scripts/post-deploy-test.sh` (`set -euo pipefail`, executable), IAM/SigV4 only — no
    `AUTH_MODE` switch, no API_KEY branch, no `x-api-key` header.
  - Resolve the API base URL: positional arg, else `API_URL`/`API_BASE_URL` env, else auto-discover
    via `aws cloudformation describe-stacks --stack-name "${STACK_NAME:-question-doctor}" --region
    "${AWS_REGION:-eu-west-1}" --query "Stacks[0].Outputs[?OutputKey=='ApiBaseUrl'].OutputValue"
    --output text`; strip the trailing slash; review URL is `"${API_URL%/}/v1/reviews"`.
  - Build signing options as an array: `--aws-sigv4 "aws:amz:${AWS_REGION:-eu-west-1}:execute-api"`,
    `--user "${AWS_ACCESS_KEY_ID}:${AWS_SECRET_ACCESS_KEY}"`, `--header "Content-Type: application/json"`,
    and add `--header "x-amz-security-token: ${AWS_SESSION_TOKEN}"` only when `AWS_SESSION_TOKEN` is set.
  - Fail fast with exit 2 when AWS credential env vars are missing or the URL cannot be resolved.
  - Positive test: POST a synthetic valid `SINGLE_ANSWER` sample question (heredoc constant) signed,
    assert HTTP 200 and body contains an `assessments` array; exit 1 on failure.
  - Negative test: POST the same payload UNSIGNED, assert HTTP 403 (IAM enforced); exit 1 on failure.
  - Content-free: never echo credentials, the session token, or full question/response bodies; print
    only statuses, pass markers, and a bounded (~300 char) excerpt on failure; exit 0 only when both
    assertions pass. No committed secrets.
  - _Requirements: 7.1, 7.2, 7.3, 7.4, 7.5, 7.6, 7.7_

- [ ] 4. Verify the security steering doc is IAM-only
  - Read `.kiro/steering/security-policies.md` "API Security & Access Control" and confirm the
    orchestrator's IAM-only edit is present and internally consistent (IAM/SigV4 only; no API key,
    usage plan, or quota).
  - Only adjust wording if some residual text still contradicts IAM-only; do not revert the existing
    edit.
  - _Requirements: 8.1_

- [ ] 5. Final verification (no deploy, zero AWS calls)
  - Run `sam validate --lint` from `deployment/aws/sam/` and confirm exit 0 (pre-existing SnapStart
    `W2530` warnings acceptable; errors are not).
  - Run `bash -n scripts/post-deploy-test.sh` and confirm no syntax errors; run `shellcheck` on it if
    available and resolve or justify findings.
  - Do not deploy and do not run the demo script against any endpoint.
  - _Requirements: 9.1, 9.2, 9.3_
