# Design Document

## Overview

Switch the QuestionDoctor review API from API-key authentication to AWS IAM (SigV4) **only**, and add
a MockNest-style IAM/SigV4 post-deploy smoke test for the demo. The surface area is deliberately
small: edit `deployment/aws/sam/template.yaml`, add `scripts/post-deploy-test.sh`, verify the
`.kiro/steering/security-policies.md` wording, then validate locally. No code in `software/**`
changes, and this spec performs **zero AWS calls** — editing the template does not deploy it, and the
script is authored but not run here. Deploying and running the demo are explicitly separate, later
manual actions (`./deploy.sh`, then `scripts/post-deploy-test.sh`), out of scope for this spec's
tasks.

Technology stack (locked): AWS SAM (`AWS::Serverless-2016-10-31`) for IaC; API Gateway REST API with
`AWS_IAM` authorization; stage-level `MethodSettings` for throttling; a Bash + curl + AWS CLI script
for the smoke test. No CDK, no Terraform. Default region `eu-west-1`.

## Template changes (`deployment/aws/sam/template.yaml`)

The current `QuestionDoctorApi` block is:

```yaml
QuestionDoctorApi:
  Type: AWS::Serverless::Api
  Properties:
    StageName: prod
    Auth:
      ApiKeyRequired: true
      UsagePlan:
        CreateUsagePlan: PER_API
        Throttle: { BurstLimit: 20, RateLimit: 10 }
        Quota:    { Limit: 10000, Period: MONTH }
```

It becomes IAM-only, regional, with throttling moved to `MethodSettings`:

```yaml
QuestionDoctorApi:
  Type: AWS::Serverless::Api
  Properties:
    StageName: prod
    EndpointConfiguration:
      Type: REGIONAL
    Auth:
      DefaultAuthorizer: AWS_IAM
    MethodSettings:
      - HttpMethod: "*"
        ResourcePath: "/*"
        ThrottlingRateLimit: !Ref ThrottleRateLimit
        ThrottlingBurstLimit: !Ref ThrottleBurstLimit
```

The `ApiKeyRequired`, `UsagePlan`, `Throttle`, and `Quota` keys are removed entirely. This mirrors
the IAM-mode API in MockNest's template
(`/Users/e.maslova/Kiro/mocknest-serverless-recovered/deployment/aws/sam/template.yaml`), whose
IAM API uses `DefaultAuthorizer: AWS_IAM` + `MethodSettings` throttling; the usage plan there is
part of MockNest's API-key path only and is intentionally not carried over.

Two new `Parameters` are added alongside the existing ones (`BedrockReviewModelId`,
`AiReviewEnabled`, `ExpensiveModelEnabled`, `LogRetentionDays`), carrying today's hard-coded values
forward as defaults so behaviour is unchanged:

```yaml
ThrottleRateLimit:
  Type: Number
  Default: 10
  MinValue: 1
  Description: Steady-state requests/sec for API Gateway throttling (was UsagePlan RateLimit).
ThrottleBurstLimit:
  Type: Number
  Default: 20
  MinValue: 1
  Description: Burst capacity for API Gateway token-bucket throttling (was UsagePlan BurstLimit).
```

**Why `MethodSettings` and not a usage plan.** `MethodSettings` throttling is a property of the
deployment stage and is independent of the authorizer — it applies under `AWS_IAM` just as it did
under API keys. A `UsagePlan` is the mechanism that binds throttles/quota to *API keys*; with no API
keys it has nothing to bind to, so it is removed rather than reshaped. The monthly `Quota` is dropped
because a quota is also an API-key-only construct; the settled decision keeps throttling but not a
quota.

**Why REGIONAL (rationale, recorded per the decision).** The current template is implicitly `EDGE`
(the REST API default), which fronts the API with a CloudFront distribution. QuestionDoctor's callers
are co-located server-to-server clients (content teams and a question-generator backend) using SigV4,
and the single endpoint returns one JSON `ReviewReport` after a Bedrock round-trip. There is no
geographically distributed browser audience and no cacheable/static content, so the CloudFront edge
layer adds a hop and TLS/latency overhead with no benefit. `REGIONAL` keeps the request on the
shortest path to the Lambda. Note this is **not** MockNest's reason — MockNest chose REGIONAL to
avoid CloudFront buffering that defeats SSE/streaming; QuestionDoctor has no streaming, so the
justification here is purely co-located-caller + IAM + no-edge-cache, not streaming.

**GatewayResponses (unchanged, revalidated under IAM).** The four existing `AWS::ApiGateway::GatewayResponse`
resources stay exactly as they are:
`MISSING_AUTHENTICATION_TOKEN` (403), `UNAUTHORIZED` (403), `REQUEST_TOO_LARGE` (413), and
`THROTTLED` (429), each re-templating to `{"error": "..."}` with
`gatewayresponse.header.Content-Type: "'application/json'"`. Under IAM these 403 responses are the
exact ones that fire for unsigned requests (`MISSING_AUTHENTICATION_TOKEN`) and for signed-but-denied
requests (`UNAUTHORIZED`), so the uniform error contract holds for the demo's negative test.

**Outputs.** `ApiBaseUrl` is unchanged. `ReviewEndpoint`'s description changes from
`"Full review endpoint (requires the x-api-key header)."` to describe IAM/SigV4 — callers sign
requests with AWS credentials (SigV4) and need `execute-api:Invoke` on the API ARN. There is no
API-key-id output in the current template, so there is nothing to remove there; the task simply
confirms none is added.

**Unchanged, protected.** The `ReviewFunction` resource — `FunctionName`, `java25`/`arm64`,
`SnapStart.ApplyOn: PublishedVersions`, `AutoPublishAlias: live`, environment variables, the
`POST /v1/reviews` event, and especially the least-privilege `bedrock:InvokeModel` statement scoped
to `arn:aws:bedrock:${AWS::Region}::foundation-model/${BedrockReviewModelId}` and the matching
inference-profile ARN — is **not touched**. Likewise `ReviewFunctionLogGroup` and the `Globals`
block.

## Script design (`scripts/post-deploy-test.sh`)

A single Bash script, `set -euo pipefail`, IAM/SigV4 only — no `AUTH_MODE` switch and no `API_KEY`
branch (the MockNest original is dual-mode; this one keeps only the IAM path). It models MockNest's
structure (arg/env resolution, a `parse_response` helper that splits body from the trailing
`%{http_code}`, and per-test assert-and-exit) but trims it to the two assertions QuestionDoctor's
demo needs.

**URL resolution.** The API base URL resolves in this precedence: (1) first positional argument, else
(2) `API_URL`/`API_BASE_URL` env var, else (3) auto-discovery from CloudFormation:

```bash
aws cloudformation describe-stacks \
  --stack-name "${STACK_NAME:-question-doctor}" \
  --region "${AWS_REGION:-eu-west-1}" \
  --query "Stacks[0].Outputs[?OutputKey=='ApiBaseUrl'].OutputValue" \
  --output text
```

The stack name defaults to `question-doctor` and is overridable via `STACK_NAME`. A trailing slash is
stripped; the review URL is `"${API_URL%/}/v1/reviews"`. Auto-discovery is the only `aws` call the
script makes and it only runs when no URL was supplied — it is a read-only describe, and it happens
at *demo time*, never during this spec.

**Signing.** Signed requests are built as a curl option array (so `set -u` is safe and the
session-token header is conditional):

```bash
SIGV4_OPTS=(
  --aws-sigv4 "aws:amz:${AWS_REGION:-eu-west-1}:execute-api"
  --user "${AWS_ACCESS_KEY_ID}:${AWS_SECRET_ACCESS_KEY}"
  --header "Content-Type: application/json"
)
[ -n "${AWS_SESSION_TOKEN:-}" ] && SIGV4_OPTS+=(--header "x-amz-security-token: ${AWS_SESSION_TOKEN}")
```

**Sample payload.** A minimal valid `SINGLE_ANSWER` question (stem, 3 options with exactly one
`isCorrect: true`, no exam context) matching the public request contract from the
`submit-question-for-review` spec. It is a synthetic, non-sensitive example embedded as a heredoc
constant.

**Assertions (two).**
1. *Positive* — POST the sample payload with `SIGV4_OPTS` to the review URL; capture HTTP code and
   body via `--write-out "\n%{http_code}"`. Assert the code is `200` and the body contains an
   `assessments` array (`grep -q '"assessments"'`), proving a well-formed `ReviewReport`.
2. *Negative* — POST the same payload to the same URL with **no** signing options (only
   `Content-Type`). Assert the code is `403`, proving IAM is enforced (this exercises the
   `MISSING_AUTHENTICATION_TOKEN` GatewayResponse).

**Content-free output (privacy).** QuestionDoctor is stateless and treats submitted content as
private. The script never echoes credentials, the session token, or full question/response bodies to
stdout; on success it prints only the HTTP status and a pass marker, and on failure it prints the
status and a short, bounded excerpt (first ~300 chars) for debugging — never the credentials. No
secrets are committed; all credentials come from the standard AWS env vars
(`AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`, optional `AWS_SESSION_TOKEN`).

## Error handling

| Operation | Failure condition | Recoverable? | Caller/result | Logged? |
|-----------|-------------------|--------------|---------------|---------|
| Missing AWS creds | `AWS_ACCESS_KEY_ID`/`AWS_SECRET_ACCESS_KEY` unset | Fatal | Print "set AWS credentials", exit 2 | message only |
| URL not resolvable | no arg/env and describe-stacks returns empty | Fatal | Print "could not determine API URL (set API_URL or STACK_NAME)", exit 2 | message + stack name, never creds |
| Positive test | HTTP ≠ 200 or body lacks `assessments` | Fatal for the run | Print status + bounded excerpt, exit 1 | status + excerpt |
| Negative test | HTTP ≠ 403 | Fatal for the run | Print "IAM not enforced: expected 403, got N", exit 1 | status only |
| All assertions pass | — | — | Print summary, exit 0 | pass markers only |

The script fails fast (`set -euo pipefail`) and uses explicit exit codes: `2` for configuration
problems, `1` for a failed assertion, `0` for success. The individual curl calls drop `--fail` so a
non-2xx response is inspected (and asserted) rather than aborting the script before the assertion
runs.

## Input validation

- **CLI arg / env URL** — optional; if present it must be non-empty after trimming the trailing
  slash; no scheme check beyond what curl enforces (a bad URL surfaces as a failed assertion).
- **AWS credential env vars** — required for the signed test; absence is a fatal config error (exit
  2) before any request.
- **`STACK_NAME` / `AWS_REGION`** — optional; defaults `question-doctor` and `eu-west-1`.
- **CloudFormation Output** — `ApiBaseUrl` empty/absent ⇒ fatal config error, not a silent empty URL.

## Invariants and ownership

- **IAM-only auth** is owned by the SAM template (`Auth.DefaultAuthorizer: AWS_IAM` with no API-key
  constructs). The script only *verifies* enforcement; it does not implement auth.
- **Least-privilege Bedrock access** remains owned by the `ReviewFunction` policy statement and is
  explicitly out of bounds for edits here.
- **Content privacy** (no persisted/echoed payloads) is owned by the script's output discipline for
  this spec; the runtime side is already owned by the application layer and unchanged.

## Testing strategy

This change is a YAML template plus a Bash script. Property-based testing (PBT) does **not** apply
here — there is no Kotlin domain logic, no generative input space, and no executable branches to
quantify over. The correct rigor is static validation:

- **`sam validate --lint`** from `deployment/aws/sam/`, asserting exit 0. Pre-existing SnapStart
  `W2530` warnings are acceptable; any error fails the task. This confirms the template is
  structurally valid SAM and that the IAM/MethodSettings/REGIONAL edits parse and resolve.
- **`bash -n scripts/post-deploy-test.sh`** for syntax, plus **`shellcheck`** when available for lint
  (quoting, `set -u` safety, array usage); shellcheck findings should be clean or justified.

What cannot be unit-tested locally (and is intentionally deferred to the manual demo, out of scope
here) is the live 200/403 behaviour, since that requires a deployed stack and real credentials. The
script *is* that integration test — it is authored now and executed later by a human running the
demo.

## Out of scope (restated)

Creating the script is in scope; **running** it, deploying the stack, or making any AWS call is out
of scope for this spec's tasks. The downstream `submit-question-for-review` spec still references
API-key auth in its Req 10.1 and Req 12.5 (and its OpenAPI security scheme); reconciling that text is
noted here as a known follow-up but is not rewritten by this spec.
