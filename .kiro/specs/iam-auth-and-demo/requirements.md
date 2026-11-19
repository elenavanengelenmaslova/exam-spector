# Requirements Document

## Introduction

This is a tight Stage-1 follow-up. It switches the QuestionDoctor review API from API-key
authentication to AWS IAM (SigV4) authentication **only**, and adds a MockNest-style post-deploy
curl test script for the demo. The change is confined to the SAM template
(`deployment/aws/sam/template.yaml`), one new script (`scripts/post-deploy-test.sh`), and a
verification of the security steering doc. No application, domain, or Lambda handler code changes;
no AWS calls; nothing is deployed by this spec.

The following decisions are **settled** and are not re-opened: IAM-only auth (no configurable
AuthMode, no API key, no usage plan, no per-key quota); throttling retained via stage-level
`MethodSettings`; the endpoint becomes `REGIONAL`; the uniform `{"error": ...}` GatewayResponses are
preserved; the least-privilege `bedrock:InvokeModel` statement is unchanged.

## Glossary

- **Review_Api**: The `AWS::Serverless::Api` REST API `QuestionDoctorApi` in the SAM template.
- **IAM_Auth**: API Gateway `AWS_IAM` authorization — callers sign requests with SigV4 and need
  `execute-api:Invoke` on the API ARN.
- **Throttle_Settings**: Stage-level `MethodSettings` carrying `ThrottlingRateLimit` and
  `ThrottlingBurstLimit`, driven by template parameters.
- **Gateway_Error**: An API-Gateway-produced error (403/413/429) re-templated to the uniform
  `{"error": "<message>"}` JSON contract with `Content-Type: application/json`.
- **Demo_Script**: The new `scripts/post-deploy-test.sh` IAM/SigV4 integration test.
- **Review_Endpoint**: `POST <api-base>/v1/reviews`.

## Requirements

### Requirement 1: IAM-only authorization on the review API

**User Story:** As an operator, I want the review API protected by IAM (SigV4) only, so that callers
authenticate with AWS credentials and no API keys exist to manage or leak.

#### Acceptance Criteria

1. THE Review_Api SHALL declare `Auth.DefaultAuthorizer: AWS_IAM` so that `POST /v1/reviews` requires
   a SigV4-signed request.
2. THE Review_Api SHALL NOT declare `Auth.ApiKeyRequired`, any `UsagePlan`, or any `Quota`.
3. THE SAM template SHALL NOT introduce an `AuthMode` parameter or any `Conditions` governing auth.
4. THE SAM template SHALL NOT retain or add any API-key resource, usage-plan key, or API-key Output.

### Requirement 2: Throttling retained independently of auth

**User Story:** As an operator, I want request-rate throttling to remain in place under IAM auth, so
that the endpoint stays protected from spikes.

#### Acceptance Criteria

1. THE Review_Api SHALL configure stage-level `MethodSettings` applying `ThrottlingRateLimit` and
   `ThrottlingBurstLimit` to all methods and resource paths.
2. THE SAM template SHALL expose `ThrottleRateLimit` (default 10) and `ThrottleBurstLimit` (default
   20) parameters, carrying forward the current throttle values as defaults, and MethodSettings SHALL
   reference them.
3. WHILE the configured request rate is exceeded, THE Review_Api SHALL return HTTP 429 with the
   uniform `{"error": ...}` Gateway_Error body.

### Requirement 3: Regional endpoint

**User Story:** As an operator, I want a regional endpoint, so that co-located server-to-server IAM
callers are not routed through CloudFront for no benefit.

#### Acceptance Criteria

1. THE Review_Api SHALL declare `EndpointConfiguration.Type: REGIONAL`.

### Requirement 4: Uniform error shape preserved under IAM

**User Story:** As an API consumer, I want all edge errors in the same `{"error": ...}` shape, so that
my client handles failures uniformly whether or not a request is signed.

#### Acceptance Criteria

1. THE SAM template SHALL retain GatewayResponses for `MISSING_AUTHENTICATION_TOKEN` (403) and
   `UNAUTHORIZED` (403), each returning the uniform `{"error": ...}` body with
   `Content-Type: application/json`, for unsigned or denied requests under IAM.
2. THE SAM template SHALL retain GatewayResponses for `REQUEST_TOO_LARGE` (413) and `THROTTLED`
   (429), each returning the uniform `{"error": ...}` body with `Content-Type: application/json`.

### Requirement 5: Outputs describe IAM/SigV4

**User Story:** As a caller reading the stack outputs, I want the endpoint output to describe IAM
signing, so that I know how to authenticate.

#### Acceptance Criteria

1. THE `ReviewEndpoint` Output description SHALL describe IAM/SigV4 authentication (callers sign with
   AWS credentials and need `execute-api:Invoke` on the API ARN) and SHALL NOT mention the
   `x-api-key` header.
2. THE Outputs SHALL NOT include any API-key id value.

### Requirement 6: Least-privilege Bedrock policy unchanged

**User Story:** As a security reviewer, I want the existing scoped Bedrock permission untouched, so
that least privilege is preserved by this change.

#### Acceptance Criteria

1. THE `ReviewFunction` `bedrock:InvokeModel` statement, scoped to the configured model id, region,
   and account, SHALL remain byte-for-byte unchanged by this spec.

### Requirement 7: IAM/SigV4 post-deploy demo script

**User Story:** As a developer demoing QuestionDoctor, I want a one-command IAM-signed smoke test, so
that I can prove the deployed endpoint works and that IAM is enforced.

#### Acceptance Criteria

1. THE Demo_Script SHALL sign requests with
   `curl --aws-sigv4 "aws:amz:${AWS_REGION:-eu-west-1}:execute-api"
   --user "${AWS_ACCESS_KEY_ID}:${AWS_SECRET_ACCESS_KEY}"`, SHALL add
   `--header "x-amz-security-token: ${AWS_SESSION_TOKEN}"` only when `AWS_SESSION_TOKEN` is set, and
   SHALL send `Content-Type: application/json`.
2. THE Demo_Script SHALL default the API base URL to the value auto-discovered from the
   CloudFormation stack Outputs via `aws cloudformation describe-stacks ... --query`, and SHALL allow
   an override by positional argument or environment variable.
3. WHEN run, THE Demo_Script SHALL POST a valid sample `QuestionUnderReview` JSON to Review_Endpoint
   and SHALL assert HTTP 200 and a well-formed `ReviewReport` body (e.g. presence of an `assessments`
   array).
4. WHEN run, THE Demo_Script SHALL send an **unsigned** request to Review_Endpoint and SHALL assert
   HTTP 403, proving IAM enforcement.
5. THE Demo_Script SHALL exit non-zero on any failed assertion and exit zero only when all assertions
   pass.
6. THE Demo_Script SHALL take credentials only from the standard AWS environment variables, SHALL NOT
   contain committed secrets, and SHALL NOT echo credentials or full question text to stdout or logs.
7. THE Demo_Script SHALL have no API-key branch and SHALL NOT read or send an `x-api-key` header.

### Requirement 8: Security steering consistent with IAM-only

**User Story:** As a maintainer, I want the security steering doc to state IAM-only access, so that
guidance matches the template.

#### Acceptance Criteria

1. THE `.kiro/steering/security-policies.md` "API Security & Access Control" section SHALL state IAM
   (SigV4) authentication only, with no API key / usage plan / quota, and SHALL contain no residual
   text contradicting IAM-only; the existing orchestrator edit SHALL be verified and only corrected
   if something still contradicts IAM-only (it SHALL NOT be reverted).

### Requirement 9: Verification without deployment

**User Story:** As a maintainer, I want the template and script verified locally, so that the change
is proven correct without any AWS call or deploy.

#### Acceptance Criteria

1. WHEN `sam validate --lint` is run from `deployment/aws/sam/`, THE validation SHALL exit 0;
   pre-existing SnapStart `W2530` warnings are acceptable, errors are not.
2. WHEN `bash -n scripts/post-deploy-test.sh` is run, it SHALL report no syntax errors, and WHERE
   `shellcheck` is available it SHALL be run with no blocking findings.
3. THE spec SHALL make zero AWS calls and SHALL deploy nothing.

## Out of Scope

- Deploying the stack, running the demo script against a live endpoint, or any AWS API call.
- Application / domain / Lambda handler code, OpenAPI spec content, and request-validation logic.
- Re-introducing or re-proposing API keys, usage plans, per-key quotas, or a configurable AuthMode.
- Rewriting the downstream `submit-question-for-review` spec text that still references API-key auth
  (Req 10.1, Req 12.5 there); this follow-up only notes the impact in design.md.
