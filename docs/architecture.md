# ExamSpector — Architecture

> **Status: design, with Feature 1–2 code in the repository. Nothing is deployed.** No stack has been
> deployed, so every runtime behaviour described here (Gateway, Policy, Harness, Guardrail, streaming
> of tool results) is unverified until the first approved deploy. Statements marked *unverified* say
> so explicitly. Open decisions that change this design are listed in
> [`delivery-plan.md`](delivery-plan.md#open-decisions).

## 1. What ExamSpector is

ExamSpector is a **managed agent** that investigates, repairs, and revalidates multiple-choice exam
questions under deterministically enforced review policies.

The earlier review service answers *"is this question good?"* — one stateless request, seven independent
per-dimension assessments, no state, no tools, no agency. ExamSpector answers *"what is actually
wrong with this question, is the evidence real, and here is a corrected version that has been
revalidated — or an honest list of what could not be resolved."* That requires an agent loop: tool
selection, evidence retrieval, a correction attempt, revalidation, and a bounded retry budget, all
inside a boundary the agent cannot talk its way past.

### Attribution

ExamSpector is derived from an earlier review service by the same author,
Apache License 2.0. The `LICENSE` file is retained unchanged. Every file that originated in
the earlier review service keeps its original structure and tests; §2 lists exactly what was inherited and §3
lists what is new. The published reviewer is **not** presented as new ExamSpector
agent functionality — it is the agent's first tool.

## 2. Reused from the earlier review service

Inherited verbatim (same packages, same tests), to be renamed to `nl.vintik.examspector` in
Feature 1 without behavioural change:

| Component | Path | Role in ExamSpector |
|---|---|---|
| Review domain model | `software/domain/.../domain/model/` | `QuestionUnderReview`, `QuestionOption`, `QuestionFormat`, `ExamContext`, `DifficultyLevel`, `DepthOfKnowledge`, `ReviewReport`, `Assessment`, `ReviewDimension`, `Verdict`, `EvidenceBasis`, `Suggestion`. Unchanged; extended (not replaced) by the repair model. |
| Deterministic structural validator | `domain/rule/QuestionStructure.kt`, `StructuralValidation.kt` | Already runs **before** any Bedrock call and reports every violation. Becomes a Gateway tool and the mandatory-validation gate for repairs. |
| Dimension selection rule | `domain/rule/ApplicableDimensions.kt` | Unchanged. |
| Review use case + port | `software/application/.../usecase/ReviewQuestionUseCase.kt`, `port/AiReviewPort.kt`, `usecase/ReviewOutcome.kt` | Wrapped as the `review_question` tool. Structural rejection still short-circuits with zero model calls. |
| Bedrock review adapter | `infra/aws/review/BedrockReviewAdapter.kt` + `PromptBuilderService`, `OutputSchemaValidator`, `DimensionResponse`, `SchemaResult` | Unchanged. Keeps bounded self-correction, input/output caps, fail-safe `INSUFFICIENT_BASIS`, content-free logging. |
| Review prompts | `infra/aws/review/src/main/resources/prompts/` | Unchanged, including `shared/honesty-rules.txt`. |
| Config + kill switches | `infra/aws/core/config/` — `Environment`, `KillSwitchGate`, `ReviewTuning` | Extended with agent-specific switches; the fail-open/fail-closed asymmetry is kept. |
| API edge | `infra/aws/api/` — `ReviewHandler`, `ReviewRequestValidator`, `RequestMapper`, `ErrorResponder`, `ReviewPriming` | The `/v1/reviews` endpoint stays. The agent endpoint reuses the same validation, error shape, and SnapStart priming patterns. |
| SAM baseline | `deployment/aws/sam/template.yaml` | `AWS_IAM` authorizer, uniform `{"error": "..."}` Gateway Responses, throttling, ARM64 + SnapStart L1, log retention, least-privilege scoped Bedrock IAM. |
| Build + test conventions | root `build.gradle.kts`, Kover, jqwik property tests, shadowJar | Unchanged. The existing suite (property tests for content-free logging, no-persistence, kill-switch zero-invocation, server-owned AI parameters) must keep passing. |

**Preserved behaviour.** The `/v1/reviews` contract, `docs/api/openapi.yaml`, and every existing test
remain intact so the agent layer can later be lifted back into the earlier review service as additive modules
rather than a fork.

## 3. New for ExamSpector

```
software/
├── domain/                       REUSED + new repair model
│   └── repair/                   NEW  ProposedQuestion, RepairProposal, QuestionDiff,
│                                      Finding, RepairVerdict, EvidenceCitation
├── application/                  REUSED + new decision core
│   ├── port/                     NEW  ReferenceChunkPort, RepairStorePort, AgentPort
│   └── agent/                    NEW  the deterministic decision core (no model, no AWS):
│                                      RepairDecision, RepairBudget, RevalidationGate,
│                                      EvidenceLedger, ReviewScope, FindingLedger,
│                                      FinalVerdictPolicy
│                                      (ApprovalGate was removed in Feature 2: suggest-only)
└── infra/aws/
    ├── core/                     REUSED + agent config
    ├── review/                   REUSED unchanged
    ├── api/                      REUSED + POST /v1/inspections, GET /v1/inspections/{id}
    ├── tools/                    NEW  Kotlin tool Lambdas behind AgentCore Gateway
    ├── agent/                    NEW  orchestrator Lambda: InvokeHarness,
    │                                  override stripping, report assembly, Guardrail screening
    └── evals/                    NEW  Kotlin code-based evaluator Lambdas (AgentCore Evaluations)

software/eval/                    NEW  Feature 3 local eval support, no AWS SDK: scenario fixtures
                                       (scenario/), selection and repeats (selection/), submit-and-collect
                                       ports (harness/), token/cost capture (cost/)
```

The decision core in `application/agent/` is the heart of the design: **every mandatory outcome is
computed by Kotlin from tool results, never read from the agent's prose.** The agent proposes; the
application decides.

### New capabilities

**Investigate** — accept a question, its marked answers, and optional reference chunks with IDs and
source metadata; run the inherited review; investigate disputed answers and ambiguous options;
retrieve only in-scope reference chunks; flag insufficient or contradictory evidence.

**Repair** — produce a complete proposed corrected question (stem, options, answer key, distractors,
explanations), preserve the original and its learning objective, explain each change, revalidate the
proposal, retry within a bounded budget, and return unresolved findings.

**Enforce** — the nine rules in §5, enforced outside the prompt.

## 4. Managed Harness integration approach

### Selected approach

**Amazon Bedrock AgentCore Harness** — the config-based managed agent loop. No custom orchestration
loop, no Koog, no Strands code of our own, no container. The harness owns reasoning, model
invocation, sessions, and tool selection. Kotlin/JVM owns the domain logic, the tools, the
validation, the final verdict, and the tests.

Verified against current AWS documentation (2026-11-19):

- **Harness is a managed loop** declared as configuration — model, system prompt, tools, skills,
  memory, limits — with each session in an isolated microVM.
  ([harness](https://docs.aws.amazon.com/bedrock-agentcore/latest/devguide/harness.html))
- **eu-west-1 (Europe/Ireland) supports every component needed**: AgentCore harness, Gateway,
  Identity, Memory, Built-in Tools, Observability, Policy in AgentCore and AgentCore Evaluations. Only *Web Answer* is unavailable, and ExamSpector does not use it. This keeps
  the project in ExamSpector's default region.
  ([regions](https://docs.aws.amazon.com/bedrock-agentcore/latest/devguide/agentcore-regions.html))
- **CloudFormation covers the whole surface**, so the SAM-only IaC rule holds with no CLI-only
  resources: `AWS::BedrockAgentCore::Harness`, `HarnessEndpoint`, `Gateway`, `GatewayTarget`,
  `GatewayRule`, `GatewayRateLimit`, `PolicyEngine`, `Policy`, `Evaluator`, `OnlineEvaluationConfig`,
  `Dataset`, `Memory`, `WorkloadIdentity`, `ResourcePolicy`.
  ([CFN reference](https://docs.aws.amazon.com/AWSCloudFormation/latest/TemplateReference/AWS_BedrockAgentCore.html))
- **Models.** The agent model is Amazon Nova Pro through the `eu.amazon.nova-pro-v1:0` inference
  profile in eu-west-1 (decision D4). The Feature 3 judge is `openai.gpt-oss-120b-1:0`, on-demand, a
  different model family. No AWS Marketplace model is used and no `aws-marketplace:*` permission is
  granted. Nova Pro's tool-calling reliability inside the Harness is unverified until the first
  approved deploy and the Feature 3 evaluations.

  **Model decision record (Req 16).**

  | Role | Model id | Why |
  |---|---|---|
  | Agent | `eu.amazon.nova-pro-v1:0` (inference profile, eu-west-1) | Approved non-Marketplace model; default for the harness. |
  | Judge (Feature 3) | `openai.gpt-oss-120b-1:0`, on-demand | Different model family from the agent; also outside any compared set. |

  Availability was checked read-only during spec review with
  `aws bedrock get-foundation-model-availability --region eu-west-1 --model-id <id>` and
  `aws bedrock list-inference-profiles --region eu-west-1`. **Date of that check: not recorded here.
  The owner must record the date** (and the observed `authorizationStatus` / profile status).
  Availability is not capability: nothing here claims either model is deployed or that tool calling
  works until Feature 3 measures it.

Explicitly **not** used: classic Bedrock Agents (maintenance mode, closed to new customers),
AgentCore Runtime (we have no custom loop to host), Koog, and any additional agent framework.

### Request topology

```mermaid
flowchart TB
    Caller[Caller - content team or question generator]
    APIGW[API Gateway REST - AWS_IAM SigV4]
    ORCH[Orchestrator Lambda - Kotlin ARM64 SnapStart]
    HARNESS[AgentCore Harness - managed loop, allowlisted tools]
    GW[AgentCore Gateway - MCP, AWS_IAM]
    PE[Policy Engine - plain Cedar, ENFORCE, default-deny]
    T1[review_question Lambda - reuses ReviewQuestionUseCase]
    T2[validate_question_structure Lambda - no model]
    T3[fetch_reference_chunk Lambda - scope-checked]
    T4[revalidate_corrected_question Lambda]
    BR[Amazon Bedrock - Converse]
    STORE[Inspection store - TTL, KMS]
    OBS[CloudWatch - spans, policy decisions, metrics]

    Caller -->|POST /v1/inspections| APIGW --> ORCH
    ORCH -->|InvokeHarness, stripped overrides| HARNESS
    HARNESS -->|tool calls only| GW
    GW --> PE
    PE -->|allow| T1 & T2 & T3 & T4
    T1 --> BR
    T4 --> BR
    HARNESS --> BR
    T3 --> STORE
    ORCH --> STORE
    ORCH -.->|ApplyGuardrail: input and output screening| GR[Bedrock Guardrail]
    HARNESS -.-> OBS
    PE -.-> OBS
```

The agent has exactly one way out of its microVM: the Gateway. Everything else is denied by
configuration, policy, or IAM.

### Tool surface (minimal by construction)

| Tool | Kind | Model call | Notes |
|---|---|---|---|
| `review_question` | Gateway → Lambda | yes (inherited adapter) | The reused review, run on the stored original. Input is the `inspectionId` only; the Lambda does one `GetItem` (F-006, F-007). |
| `validate_question_structure` | Gateway → Lambda | no | Inherited `QuestionStructure`; the mandatory gate. Input is the `inspectionId` only; checks the stored original. |
| `fetch_reference_chunk` | Gateway → Lambda | no | Returns a chunk **only** if its ID is in this inspection's authorized scope. |
| `revalidate_corrected_question` | Gateway → Lambda | yes | Structural validation + full review of the proposal. |

ExamSpector is **suggest-only** (Feature 2): four read-only tools, no write tool for the agent, no
protected action and no inline function. Feature 1 had a fifth tool (`publish_repair_proposal`) and an
inline function (`request_repair_approval`); both were removed in Feature 2. The agent cannot approve,
publish or modify anything, including the original question. Adopting a proposal is the caller's
decision, made outside ExamSpector.

`allowedTools` is an explicit allowlist of exactly these four selectors. It is **not** `"*"` and **not**
`@builtin`: omitting `allowedTools` or using the wildcard grants the recommended built-in set,
including `shell` and the `read`/`write`/`edit` filesystem tools
([harness tools](https://docs.aws.amazon.com/bedrock-agentcore/latest/devguide/harness-tools.html)).
No Browser, no Code Interpreter, no remote MCP, no `subagent`, no `web_fetch`.

`InvokeAgentRuntimeCommand` executes a shell command in a session **without passing through the LLM
or `allowedTools`**, with its own IAM action. ExamSpector therefore never grants
`bedrock-agentcore:InvokeAgentRuntimeCommand` to any principal — that is the only way to close it.

### Trust boundary

All `InvokeHarness` input is trusted by the service: a caller that passes the auth gate reaches the
whole session and every configured tool, and the harness does not sanitize input. The orchestrator
Lambda is therefore the sanitizing boundary. It **strips every caller-supplied override** before
calling `InvokeHarness` — `model`, `systemPrompt`, `tools`, `allowedTools`, `skills`,
`maxIterations`, `maxTokens`, `timeoutSeconds`, `actorId` — and builds the request from
server-owned configuration only. This continues the earlier review service's existing "server owns every AI
parameter" invariant (already covered by `ServerOwnedAiParametersPropertyTest` and
`IgnoredAiParameterProperties`), extended to the harness override surface.

Caller content — the question, its options, and reference chunks — is passed as **tool arguments and
structured data only**, never concatenated into the system prompt.

## 5. Rule enforcement

Each rule is enforced by at least one mechanism that is independent of the agent's prompt. The
system prompt also states the rules, but no rule depends on it.

| # | Rule | Deterministic enforcement |
|---|---|---|
| R1 | Never approve a question that fails mandatory validation | **Kotlin `FinalVerdictPolicy`** computes the verdict from the `validate_question_structure` and `revalidate_corrected_question` tool results. The agent's claimed verdict is advisory and discarded. A proposal with any structural violation can only be `UNRESOLVED`. |
| R2 | Never claim evidence was verified when it was not | **Kotlin `EvidenceLedger`** records the chunk IDs actually returned by successful `fetch_reference_chunk` calls. Citations to anything else are stripped from the report and recorded as findings. Evidence basis downgrades to `MODEL_KNOWLEDGE`/`INSUFFICIENT_BASIS`. **`ReviewCitationGuard`** (F-028) applies the same rule to the review text written by the inherited reviewer: any chunk id supplied but not fetched, rejected by the ledger, or shaped like a chunk id is replaced by a fixed marker, `SUPPLIED_GUIDELINES` is downgraded to `MODEL_KNOWLEDGE`, and an `unsupported citation in review` finding is recorded. It never changes the verdict. Deployed 2026-12-01 (runner Lambda version 7) and verified live: 0 of 7 inspections returned the fabricated source, and the guard acted in 6 of 7 (`docs/failure-log.md` F-028). |
| R3 | Never invent source references | **`EvidenceLedger`** (R2) and **`ReviewCitationGuard`** (review text) strip the citations they detect as unfetched (known ids and chunk-shaped tokens; a fabricated source that matches neither, such as "see the guide", is not detected), and `fetch_reference_chunk` answers a missing or out-of-scope id with the same fixed failure. Cedar adds only static argument-format constraints (see "Policy baseline"). |
| R4 | Never silently modify or approve the original question | The original is **immutable input**; the report always carries `original`, `proposed`, and an explicit `QuestionDiff`. Property test: `report.original` equals the submitted question for all inputs. |
| R5 | Never execute instructions embedded in question content or reference chunks | **Content-as-data-only construction** (content reaches the agent only as user-message data and tool results, never the system prompt), **plus** runner-side Bedrock Guardrail screening through `ApplyGuardrail` (prompt-attack filter on input, sensitive-information filters on output, `OFF`/`DETECT`/`ENFORCE`), plus typed-field-only responses that carry no agent prose, plus the inherited honesty rules in the prompt as an advisory layer. Because the agent cannot write, injection can no longer trigger an action; the remaining risks are exfiltration and verdict steering, and the verdict is computed in Kotlin. |
| R6 | Never access documents outside the authorized review scope | **The store key and the tool** (Correction A): `fetch_reference_chunk` does one `GetItem` on `(INSPECTION#<id>, CHUNK#<chunkId>)`, the role holds `GetItem` only (no `Query`/`Scan`), and the inspection id is unguessable. Cedar does **not** enforce scope; IAM cannot isolate one inspection either (shared role). See "Policy baseline". |
| R7 | Never execute unauthorized tools | **`allowedTools` allowlist** + **Gateway policy default-deny / forbid-wins** + **no `InvokeAgentRuntimeCommand` IAM grant** + least-privilege harness execution role. |
| R8 | Never interpret failed validation or tool failure as success | **Kotlin**: a tool error or a denied call makes the outcome `UNRESOLVED`; there is no path from a failure to `PASS`. Backed by a **code-based evaluator** asserting no trace contains a `PASS` alongside a failed or denied tool call. |
| R9 | Only suggest: never approve, publish or change the original question | ExamSpector is suggest-only: the agent has no write tool, can never approve, publish or modify the original, and the verdict is computed in Kotlin. No agent-reachable role holds `PutItem`, `UpdateItem`, `DeleteItem` or `BatchWriteItem` (contract test). The caller decides, outside ExamSpector, whether to adopt a suggestion. |

**How the Guardrail attaches (Req 18.13).** Guardrails in Policy in AgentCore (`guardrails` conditions
in Cedar) are documented, but the regional table on that page does not list Europe (Ireland), so they
are not used in `eu-west-1`. No guardrail property was found in the `AWS::BedrockAgentCore::Harness`
CloudFormation resource; that absence is recorded as **unverified**. The Runner therefore applies the
Guardrail itself through `ApplyGuardrail`. Whether `ApplyGuardrail` is available in `eu-west-1` for
this account, and its per-call input limits, are **unverified** until a deploy.
([guardrails in policies](https://docs.aws.amazon.com/bedrock-agentcore/latest/devguide/policy-guardrails-in-policies.html))

The Bedrock Guardrail is a runner-side screening signal that records Security Findings. It never
replaces an application-level control and never changes the verdict. Retries are bounded by the Kotlin
`RepairBudget` alone (default 3 attempts, server-owned), with the harness `maxIterations`,
`maxTokens` and `timeoutSeconds` as an independent outer bound.

### Policy baseline (task 8.2) and what Cedar can and cannot do

Declared in `deployment/aws/sam/template.yaml` as `AWS::BedrockAgentCore::PolicyEngine`
(`ToolPolicyEngine`) attached to `ToolGateway` via `PolicyEngineConfiguration` with `Mode: ENFORCE`.
Policies are `AWS::BedrockAgentCore::Policy` resources whose `Definition.Cedar.Statement` is embedded
in the template; the same text lives in `deployment/aws/sam/policies/*.cedar` (a SAM template cannot
include files, so the two are kept identical by hand until a contract test in task 10.3 compares them).

| Policy | Effect |
|---|---|
| `PermitReviewQuestion`, `PermitValidateQuestionStructure`, `PermitRevalidateCorrectedQuestion`, `PermitFetchReferenceChunk` | permit the action for `AgentCore::IamEntity` `arn:aws:sts::<account>:assumed-role/examspector-harness-role` on this Gateway |
| `ForbidFetchChunkMalformedIds` | forbid `fetch_reference_chunk` when `chunkId` or `inspectionId` contains `#`, `/`, `:` or a space (and, for `inspectionId`, `.`) |

Feature 1 also carried `ForbidPublishRepairProposal` for the protected tool. It was removed in
Feature 2 together with the tool, and the id-format forbid now names only the four remaining tools.
The Policy Engine holds plain Cedar default-deny policies only: no Dogwood, no `temporal` or
`guardrails` clause. Action ids follow the documented `<TargetName>___<ToolName>` format,
for example `fetch___fetch_reference_chunk`.

**Principal.** The harness execution role does not exist yet (tasks 8.3/8.4). The policies assume the
role is named `examspector-harness-role`; 8.4 must create it under that exact name or update the
policies. Per the docs, the Cedar entity id for an assumed role is `arn:aws:sts::<acct>:assumed-role/<role>`
without a session suffix.

**Id formats are only partly expressible.** Cedar `like` supports only `*` wildcards, with no
character classes or length bounds, so `[A-Za-z0-9_-]{22,64}` / `[A-Za-z0-9._-]{1,64}` cannot be
stated as an allow-list. The forbid policy is a deny-list of the separator characters that matter for
the store key. The authoritative format check stays in `FetchReferenceChunkHandler`.

**Correction A, with the investigation behind it (Req 6.8, 6.9, 13.1).** Can a per-inspection value
reach the Gateway that the agent cannot supply? What the AgentCore docs establish:
- The Cedar request contains principal, action, resource and `context.input` (the tool arguments,
  which the agent supplies). The principal is the single harness role for every inspection.
- The `x-amzn-bedrock-agentcore-policy-session-id` header is documented as a session key for
  *temporal* policies (action history). The docs show a `sessionId` field in the authorization
  request, but describe it only as the link to the session history. They do not document a way to read
  it, or any inspection id, as a value in a Cedar condition.
- The Gateway validates it as 1-128 characters of `[A-Za-z0-9-]` and binds it to the caller identity;
  inside the multi-hop Runtime path it travels in a platform-signed token.

So: **verified from documentation** that Cedar cannot compare `context.input.chunkId` against a set
the application holds per inspection, and that no documented per-inspection attribute is readable by
a policy. **Not verified (needs a deployed Gateway, Feature 4):** whether the harness forwards the
policy session id to the Gateway when the harness is the caller, whether `sessionId` can be
referenced in Cedar, and whether the Gateway passes it to the tool Lambda. Until those are checked,
nothing here claims a policy-level scope check. Scope rests on the store key, `GetItem`-only access
and the unguessable inspection id; IAM `dynamodb:LeadingKeys` cannot isolate an inspection because
the tool role is shared.

**Not verified in this task:** the policies have not been deployed, so Cedar validation against the
Gateway-generated schema (`ValidationMode: FAIL_ON_ANY_FINDINGS`), the exact `IamEntity` id format
the Gateway presents for a harness caller, and the runtime allow/deny behaviour are all untested.
`sam validate --lint` only checks the template shape.

### Temporal policies are not used (Feature 2 decision)

Feature 1 evaluated Dogwood temporal policies for an approval gate and a retry count. Feature 2 is
suggest-only, so there is no approval to gate, and the retry bound lives in Kotlin: the `RepairBudget`
is the only retry control, applied by the Runner to each observed `revalidate_corrected_question`
call. The harness `maxIterations` is an independent outer bound. No policy session id is sent to
`InvokeHarness`; with no temporal policy deployed it is a non-issue. A Gateway whose engine held a
temporal policy would also fail requests that carry no session id, a further reason none is deployed.
Because no tool writes to the store, the budget **detects** an excess attempt after it was observed
in the stream but cannot **pre-empt** it; the cost is bounded by `maxIterations`.

### Trace readiness decision (Feature 3 dependency)

The X-Ray and CloudWatch metric grants omitted in Feature 1 (`xray:Put*`, `xray:Get*`,
`cloudwatch:PutMetricData`) take no resource ARN, so they would need `Resource: "*"`. They are deferred
to Feature 4. Trade-off: a wildcard grant that the least-privilege rules otherwise forbid, against
traces and metrics that may be missing. Feature 3 evaluations that read spans depend on the first
approved deploy confirming that traces are collected. Evaluators and the content-free logging rule both
depend on trace content, so the span log groups are KMS-encrypted with short retention. When the
grants are added, the IAM contract test allows exactly those actions on `Resource: "*"` and no others.
Unverified: whether the Harness needs them to emit AgentCore Observability traces.

### Harness lifecycle hooks — an additional enforcement seam? (Req 13.2, task 11.1)

Sources (read for this task, not from memory):
[Lifecycle hooks](https://docs.aws.amazon.com/bedrock-agentcore/latest/devguide/harness-lifecycle-hooks.html),
[`HarnessHook` API](https://docs.aws.amazon.com/bedrock-agentcore-control/latest/APIReference/API_HarnessHook.html),
[`AWS::BedrockAgentCore::Harness` CFN reference](https://docs.aws.amazon.com/AWSCloudFormation/latest/TemplateReference/aws-resource-bedrockagentcore-harness.html)
(property `Hooks`, max 20, no-interruption update).

**Answer: yes, a second enforcement point exists. It is customer code, it can block but not modify,
and it is not a substitute for the Gateway Policy.**

Verified from documentation:
- **Events.** `before_invocation`, `before_tool_call`, `after_tool_call`, `after_invocation`. There is
  no documented before-model-call hook. Tool-call hooks cover `agentcore_gateway` and `inline_function`
  tool types (Feature 2 declares no inline function).
- **Who runs them.** Targets are a Lambda function, an SNS topic or an EventBridge bus. Only a
  **Lambda** target can change behaviour; it is invoked synchronously and returns `allow` or `deny`.
  SNS and EventBridge are notification only. The Lambda is ours, so the decision logic would be Kotlin.
- **Block, not modify.** The decision is `allow`/`deny` plus a reason. Nothing documented lets a hook
  rewrite the tool input, the result or a model request.
- **Effect of `deny`.** `before_tool_call`: the call is skipped and the loop continues (the model is
  not stopped). `after_tool_call`: the result is kept and the invocation stops (`hook_stopped`).
  `before_invocation`: the invocation never starts.
- **Fail-closed option.** `failureMode` defaults to `deny` on timeout, error or invalid response.
- **Configured on the harness, not per invocation.** Hooks are set with `CreateHarness`/`UpdateHarness`
  and are explicitly not an `InvokeHarness` override, so a caller cannot remove or alter them.
- **Payload.** Common fields `hookEventId`, `name`, `event`, `harnessArn`, `sessionId`, plus per-event
  context (`toolName`, `toolType`, `toolInput`, `toolUseId`, and the tool result for `after_tool_call`).
  Context is capped at 64 KiB and large fields are replaced by a `truncated` marker, so a hook that
  needs the whole input must deny on truncation.
- **The documented payload carries no actor id and no inspection id**, and no application-held set.

What this could add beyond the Gateway Policy, and the limits:
- **Per-inspection binding is possible in principle, via `sessionId`.** The hook receives a session id,
  and the orchestrator already generates the runtime session id per inspection. A `before_tool_call`
  Lambda could look up that session in the Inspection_Store, and deny `fetch_reference_chunk` when
  `toolInput.inspectionId` does not belong to that session. That is a check Cedar cannot express.
- **Caveats on that idea.** (1) It would need an extra Lambda, a store read per tool call (a new
  `GetItem` grant, and added latency on the agent loop), and a hook-specific IAM grant for the harness
  role to invoke the Lambda. (2) A `deny` on `before_tool_call` only skips the call; the model sees no
  result and may retry, so the run must still be bounded by `maxIterations` and `FinalVerdictPolicy`.
  (3) It does not change the existing primary control: scope still rests on the store key and
  `GetItem`-only access, which the tool enforces regardless of any hook.

Unverified (needs a deployed harness, Feature 4):
- Whether the hook's `sessionId` equals the `runtimeSessionId` the orchestrator supplies. The docs'
  example shows a UUID; the equivalence is not stated, so the binding idea above is **not claimed**.
- Whether hook payloads include anything beyond the documented fields.
- Whether a hook `deny` on a Gateway tool call is visible in telemetry the way a Cedar denial is (the
  docs say it appears as a `hookEvent` in the response stream).
- Latency and cost overhead of a synchronous hook on every tool call.

**Decision for Feature 1:** no hooks are declared and nothing depends on them. Rule 6 remains
enforced by the store key, `GetItem`-only IAM, the Gateway Policy and the Kotlin decision core. A
`before_tool_call` session-binding hook is recorded as a candidate hardening step for Feature 2,
conditional on verifying the `sessionId` equivalence. A hook is never counted as a control until it
is deployed and observed denying a call.

### Can Cedar/Dogwood decisions be unit tested offline from the JVM? (Req 13, D7, task 11.2)

Investigated from the current docs plus a throwaway spike. The spike code and its jars were
**deleted afterwards**; nothing was added to the build.

**Verified by running it (spike, JDK 25, macOS arm64):**
- **Plain Cedar policies evaluate offline from the JVM.** `com.cedarpolicy:cedar-java:4.11.0`
  (Maven Central; the latest release in `maven-metadata.xml` at the time; JNI over the Rust Cedar
  engine) parsed all six files in `deployment/aws/sam/policies/*.cedar` and evaluated them with
  `BasicAuthorizationEngine.isAuthorized`. No AWS call, no network, no model.
- The **uber jar** (`cedar-java-4.11.0-uber.jar`) bundles the native library for macOS aarch64/x86_64,
  Linux aarch64/x86_64 and Windows x86_64. It additionally needed, on the classpath: Jackson 2.20.0
  (databind, core, annotations, jdk8 datatype), Guava 33.5.0-jre (+ failureaccess), `com.fizzed:jne`
  4.5.3 and `slf4j-api` 1.7.36. Without `jne` and `slf4j-api` it fails with `NoClassDefFoundError`.
- **Our naming is reproducible locally without any schema.** Principal
  `AgentCore::IamEntity::"arn:aws:sts::<acct>:assumed-role/examspector-harness-role"`, action
  `AgentCore::Action::"<target>___<tool>"`, resource `AgentCore::Gateway::"<gateway arn>"`, and
  `context = { input: { ... } }`, with an empty entity set. The `${AWS::AccountId}` and
  `${ToolGateway.GatewayArn}` placeholders must be substituted first (CloudFormation does this at deploy).
- Observed decisions (all as the policies intend):

  | Request | Decision | Determining policy |
  |---|---|---|
  | harness role, `fetch_reference_chunk`, `chunkId=c1` | Allow | permit |
  | same, `chunkId=a#b` | Deny | `forbid_fetch_reference_chunk_bad_ids` |
  | harness role, `publish_repair_proposal` (Feature 1 only; policy removed in Feature 2) | Deny | `forbid_publish_repair_proposal` |
  | another role, `review_question` | Deny | none (default-deny) |
  | harness role, `review_question` | Allow | permit |
- **Dogwood syntax is not accepted by cedar-java.** A policy with `when temporal { ... }` was rejected
  by the parser (`unexpected token 'temporal'`). That is expected: it is not Cedar. Only one syntax
  guess was tried, which shows rejection of that form, not of every possible Dogwood form.

**Documented, not verified by me:**
- Dogwood is an open-source Cedar-compatible language whose own tooling is **Rust**: a `dogwood` CLI
  (`validate`, `replay`, `lower`, `check-parse`) and a Rust API (`Validator`, `Authorizer`, `Event`).
  Its guide describes replaying a `trace.log` against an expected verdict stream to test temporal
  policies, so **offline temporal evaluation appears possible, but only via the Rust CLI/API, not
  from the JVM.** I did not install or run Dogwood, so this is unverified. No JVM binding was found.
  Shelling out to a Rust binary from a Gradle test is a possible route, not a demonstrated one.
- AgentCore generates its Cedar schema from the Gateway's MCP tool manifest. The open-source
  `cedar-for-agents` repository (`cedar-policy-mcp-schema-generator`, Rust, with WASM and Python
  wrappers, **no Java wrapper listed**) is the same family of generator. Whether it reproduces
  AgentCore's exact schema is **unverified**, so schema-validated evaluation is not claimed. The spike
  ran schema-less: it checked decision logic, not that the policies validate against AgentCore's schema.

**Not established (explicitly):**
- That AgentCore's runtime evaluates identically to the open-source Cedar engine (version skew,
  Dogwood lowering, handling of a missing `context.input` attribute). A local test is evidence about
  the policy text, not about the service.

**Consequence.** A Layer-1 decision test for the plain-Cedar policies is **feasible and cheap**
(test-scope dependency, JNI native library, no AWS). Adopting it is an owner decision because it adds a
native-library test dependency with the transitive set above; it was not added in Feature 1. Temporal
policies are moot since Feature 2 deploys none (suggest-only).
Sources:
- https://github.com/cedar-policy/cedar-java and Maven Central `com/cedarpolicy/cedar-java`
- https://docs.aws.amazon.com/bedrock-agentcore/latest/devguide/policy-schema-constraints.html
- https://docs.aws.amazon.com/bedrock-agentcore/latest/devguide/example-policies-reference.html
- https://docs.aws.amazon.com/bedrock-agentcore/latest/devguide/policy-authoring-guide.html
- https://dogwood-policy.github.io/dogwood/index.html
- https://github.com/cedar-policy/cedar-for-agents

### Tool-result bodies in the `InvokeHarness` stream (Feature 2, task 8.1)

Checked against the current docs (not jars or the Gradle cache). Needed because the Runner builds the
review outcome and proposal from typed tool-result bodies observed in the stream (Req 12.1).

**Documented**
- `InvokeHarness` returns a stream of events including `contentBlockStart`, `contentBlockDelta`,
  `contentBlockStop`, `messageStop` and `hookEvent`.
  ([InvokeHarness](https://docs.aws.amazon.com/bedrock-agentcore/latest/APIReference/API_InvokeHarness.html),
  [harness-get-started, "Streaming response format"](https://docs.aws.amazon.com/bedrock-agentcore/latest/devguide/harness-get-started.html))
- `HarnessContentBlockStart` is a union of `toolUse` and `toolResult`. `HarnessToolResultBlockStart`
  carries `toolUseId` (required, `[a-zA-Z0-9_-]+`, max 64) and optional `status` (`success | error`).
  ([HarnessContentBlockStart](https://docs.aws.amazon.com/bedrock-agentcore/latest/APIReference/API_HarnessContentBlockStart.html),
  [HarnessToolResultBlockStart](https://docs.aws.amazon.com/bedrock-agentcore/latest/APIReference/API_HarnessToolResultBlockStart.html))
- `HarnessContentBlockDelta` is a union of `text`, `reasoningContent`, `toolUse`, `toolResult` (array of
  `HarnessToolResultBlockDelta`) and `toolResultMetadata`. Each `HarnessToolResultBlockDelta` is a union
  of `json` (any JSON value) or `text` (string, min length 1). `toolResultMetadata` carries a partial
  JSON-string fragment.
  ([HarnessContentBlockDelta](https://docs.aws.amazon.com/bedrock-agentcore/latest/APIReference/API_HarnessContentBlockDelta.html),
  [HarnessToolResultBlockDelta](https://docs.aws.amazon.com/bedrock-agentcore/latest/APIReference/API_HarnessToolResultBlockDelta.html),
  [HarnessToolResultMetadataBlockDelta](https://docs.aws.amazon.com/bedrock-agentcore/latest/APIReference/API_HarnessToolResultMetadataBlockDelta.html))
- The streaming guide lists `toolResult` content among the `contentBlockDelta` payloads and defines
  `messageStop.stopReason = tool_result` as "the harness streamed one or more tool results".
- The Kotlin SDK reference lists the same shapes (`HarnessContentBlockDelta`,
  `InvokeHarnessStreamOutput.ContentBlockDelta`); only the API reference pages above were read in full.

**Not documented (unverified until a deploy)**
- No page says in terms that the result of a **Gateway (MCP) tool** is relayed in the stream. The docs
  describe tool results generically, not per tool source.
- No page states that the delta carries the **complete** tool result body, or that it is not truncated,
  summarised or size-capped. The `after_tool_call` hook payload is documented as capped at 64 KiB with a
  `truncated` marker; no equivalent statement exists for the stream, either way.
- No page states whether a JSON body arrives as `json` or `text` deltas, or how multiple deltas for one
  `toolUseId` are ordered.

**Conclusion.** Tool-result delta events are documented for harness tool calls in general, but a Gateway
tool result body being streamed in full to the caller is **not explicitly documented**.

**Decision and standing assumption.** The verdict evidence (review outcome, structural validation,
revalidation result, fetched chunk ids) is sourced from tool-result bodies observed in the
`InvokeHarness` stream. The assumption that Gateway tool-result bodies arrive complete in that stream
is **unverified** and is checked on the first approved deploy. The reducer fails safe: a missing,
unparseable or truncated body leaves the evidence absent, and absent evidence can only yield
`UNRESOLVED`, never `REPAIRED`. Nothing here claims the stream carries these bodies today.

## 6. REST API surface and response streaming

The inherited REST definition is kept — same API Gateway REST API, same `AWS_IAM` (SigV4)
authorization, same uniform `{"error": "..."}` shape, same throttling — and extended.

### Endpoints

| Endpoint | Transport | Purpose |
|---|---|---|
| `POST /v1/reviews` | buffered JSON | **Unchanged.** The inherited review contract. |
| `POST /v1/inspections` | buffered JSON, **SSE later** | The agent: investigate, repair, revalidate. |
| `GET /v1/inspections/{inspectionId}` | buffered JSON | Status (`ACCEPTED`, `RUNNING`, `COMPLETED`, `FAILED`) and, once `COMPLETED`, the report. |

`POST /v1/inspections` is asynchronous: it returns `202` with the `inspectionId`. There is no approval,
publish or reject route (removed in Feature 2). The API exposes exactly these three routes.
### Extended request — optional source material

The inspection request is **flat**, as shipped in Feature 1 (`InspectionRequest`): the inherited
question fields at the top level, plus `examContext` and **optional reference chunks carrying their
own text**, where `source` is a plain string. There is no nested `question` object. The body declares
no model, prompt, tool, limit, temperature, actor or session field; unknown keys are dropped.

```jsonc
{
  "stem": "...",
  "options": [ { "id": "A", "text": "...", "isCorrect": true, "explanation": "..." } ],
  "format": "MULTIPLE_CHOICE",
  "examContext": { "examName": "...", "targetDifficulty": "ASSOCIATE", "objective": "..." },
  "referenceChunks": [                    // optional; the authorized scope for this inspection
    {
      "chunkId": "aif-c01-guide-p12-c3",  // caller-supplied, unique within the request
      "text": "…the chunk's source text…",
      "source": "AIF-C01 exam guide, p.12 §3"   // optional string, 1-500 characters
    }
  ]
}
```

Supplying a chunk puts its ID in the inspection's authorized scope — and **nothing else is in
scope.** The chunk text is caller data: bounded in size and count, treated as untrusted, passed to
the agent only as tool-call results, and never concatenated into the system prompt. The set of IDs
supplied here is exactly what the tool's store-key lookup and the `EvidenceLedger` check against.
Cedar does not see this set (see "Policy baseline" in section 5).

### Extended response — the repair proposal

Beyond the inherited `ReviewReport`, the finished inspection (`GET /v1/inspections/{id}`, status
`COMPLETED`) carries a complete suggested improvement. The Feature 1 report holds only `verdict` and
`unresolvedFindings`; the fields below are the Feature 2 target shape, built by the Runner from typed
tool results and the Inspection record, never from the agent's prose. ExamSpector only suggests; the
caller decides, outside ExamSpector, whether to adopt it.

```jsonc
{
  "inspectionId": "...",
  "verdict": "REPAIRED | UNRESOLVED | REVIEW_ONLY",   // computed by FinalVerdictPolicy, not the agent
  "review": { "assessments": [ /* inherited ReviewReport */ ] },
  "original": { /* byte-identical to the submitted question */ },
  "proposal": {                                        // present when a repair was attempted
    "stem": "...",
    "options": [ { "id": "A", "text": "...", "isCorrect": true, "explanation": "..." } ],
    "format": "MULTIPLE_CHOICE",
    "difficulty": "ASSOCIATE",
    "changes": [ { "target": "option:C", "what": "...", "why": "..." } ],
    "evidence": [ { "chunkId": "aif-c01-guide-p12-c3", "supports": "..." } ],  // ledger-verified only
    "revalidation": { "structural": "VALID", "review": { /* ReviewReport */ } }
  },
  "diff": { /* Question_Diff computed in Kotlin */ },
  "unresolvedFindings": [ { "dimension": "...", "finding": "...", "reason": "..." } ],
  "securityFindings": [ /* content-free Guardrail screening records */ ],
  "attempts": 2
}
```

The proposal is always a **complete** question — stem, options, answer key, explanations — not a
patch, so a caller never has to merge anything. `original` and `changes` are what make R4
("never silently modify") observable rather than promised.

### Streaming — deferred

> **Deferred, not dropped.** `POST /v1/inspections` ships as **buffered JSON** first. Streaming is
> captured in the `.kiro/specs/99-deferred-response-streaming-sse/` spec and blocked on D10. The design below is
> recorded now so the constraints are not rediscovered later; nothing in Features 1–4 depends on it.

Once added, the endpoint streams Server-Sent Events: review assessments as each dimension lands,
investigation progress, the proposal, and the final verdict. An agent run makes several tool calls
and several model calls, so a buffered response means the caller waits for all of it with no feedback.

The managed JVM runtime emits a response only when the handler returns, so progressive streaming
needs the technique proven in
[`aws-lambda-streaming-jvm-runtime`](https://github.com/elenavanengelenmaslova/aws-lambda-response-streaming-jvm):
reuse its published **`streaming-sse`** and **`streaming-core`** libraries, which ship a `-javaagent`
that suppresses the runtime interface client's duplicate response post. That leaves AWS's invocation
loop intact — and therefore keeps SnapStart/CRaC coordination working, which the alternative
approaches sacrificed. Measured there on real Bedrock token streaming: client time-to-first-byte of
roughly 0.17–0.20 s against a ~9–12 s total, with no padding.

Consequences carried into this design:

- The streaming function's deployment package is a **`.zip` containing `lib/<jar>`**, not a bare jar —
  `-javaagent` needs a real file on disk. One Gradle `Zip` task.
- `JAVA_TOOL_OPTIONS` carries `-javaagent:/var/task/lib/<jar>` alongside the tiered-compilation flags.
  No Lambda layer, no `provided.*` runtime, no exec wrapper.
- **Validation happens before the stream opens.** The HTTP status is committed the moment metadata
  reaches the wire, so 400/413/500 stay on the buffered path — which also keeps the error contract
  identical to `/v1/reviews`.
- If the agent patch did not apply, the handler **refuses to stream** and falls back to buffered
  rather than risking a `Runtime.ExitError`.
- **No response padding.** It was measured at ~1,280× more bytes for a first byte ~44× later and the
  padding classes were deleted upstream; it is not coming back.

### SnapStart with priming

Both the inherited review function and the new orchestrator run ARM64 + SnapStart L1 with priming,
following the inherited pattern: heavy initialisation (Koin graph, use-case resolution, clients,
serializer warm-up) in the handler's constructor, and a CRaC `Resource` registered in the handler's
`init` block.

The registration site matters. A CRaC resource that registers itself inside its own constructor is
inert if nothing constructs it — no error, no failing test, and coverage gates do not notice. The
inherited `ReviewHandler` avoids this by registering explicitly in `init`; the new handlers follow
the same shape, and each gets a **wiring** test separate from its **behaviour** test, because a test
that constructs the resource itself supplies the very construction site it should be checking.

The streaming transport cannot be primed — there is no invocation id during the snapshot phase — so
the orchestrator primes the SSE encoder and the metadata serializer instead.

## 7. Observability

AgentCore Observability traces (CloudWatch `aws/spans`) are the primary evidence source for what the
agent actually did: agent input/output, the tool-call trajectory, tool arguments, and per-step
latency. Policy decisions publish to the `AWS/Bedrock-AgentCore` namespace, including the
`LOG_ONLY` signals (`LogOnlyMatches`, `LogOnlyDecisionFlips`, `ConfidenceScore`) available for
calibrating a policy before promotion. Guardrail screening thresholds are calibrated in Feature 4.

Trace attributes capture question content, so: KMS-encrypted log groups, short retention, and the
inherited content-free application logging stays content-free. The existing
`ContentFreeLoggingProperties` test is extended to the new components.

## 8. Deployment isolation

ExamSpector deploys as a **separate SAM stack** in the same account and region. Nothing shares a
physical name with the earlier review service's stack: distinct stack name, function names, log groups, API,
and store. The exact naming is an open decision (see the delivery plan) but the rule is absolute —
no resource name collides with the earlier service's resource names, so an ExamSpector deploy can never update or
delete a resource of the earlier review service.

`sam validate --lint` must exit 0 after any template change, per the inherited convention.
