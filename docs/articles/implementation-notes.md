# Implementation Notes — ExamSpector (Feature 1: Foundation and Managed Harness)

A working scratchpad feeding the living article (`building-examspector-managed-agent.md`). Capture raw
material here first; promote verified, polished details into the article at milestone boundaries.
Keep entries factual. Never invent performance or cost numbers: record only measured values. Never
store secrets here.

Status of everything below: **nothing is deployed.** Every claim is about code, templates and local
tests, or is explicitly marked unverified.

The inherited QuestionDoctor Stage-1 notes are preserved unchanged in
`docs/articles/archive/questiondoctor-implementation-notes.md` (see the appendix at the end).

## 1. Decisions and trade-offs

- **Harness model is an open decision (D4).** `AgentModelId` has **no default on purpose**: a deploy
  without `--parameter-overrides AgentModelId=<id>` fails rather than choosing a model silently. When D4
  closes: set the parameter `Default` (Req 14.8); verify the id with `aws bedrock list-inference-profiles`
  / `list-foundation-models` in the deployment region and record it (14.3); record the agent model, the
  inherited review model and the reasons in `docs/architecture.md` (14.9); scope the execution role's
  Bedrock grant to that model and its inference-profile ARNs. The judge model is not chosen here (14.10).
- **Harness limits are chosen, not measured.** `maxIterations 20`, `maxTokens 16000` per invocation,
  per-call model `maxTokens 4096`, `temperature 0.1`, `timeoutSeconds 240`, truncation `summarization`
  (`summaryRatio 0.3`, `preserveRecentMessages 4`), memory `Disabled`. No skills, remote MCP, browser or
  code interpreter. The runner Lambda timeout must exceed the harness timeout. Revisit against real runs.
- **Server owns every harness parameter.** The request builder sets only the harness ARN, `qualifier`
  (endpoint name), the generated `runtimeSessionId`, the three explicit limits and one user message.
  `model`, `systemPrompt`, `tools`, `allowedTools`, `skills` and `actorId` are never set, so the harness
  resource's own configuration applies. A property test feeds arbitrary override fields (any case, any
  nesting) and asserts the resulting `InvokeHarnessRequest` is identical bar the session id.
- **Failure is never success, by construction.** The runner fails the inspection on any stream error or
  limit stop reason; only a clean transcript reaches `FinalVerdictPolicy`, which sees observed tool
  results only. The agent's closing prose never reaches the runner. Async retries are off
  (`MaximumRetryAttempts: 0`), so a failed run is recorded `FAILED` and never silently re-run.
- **Least-privilege execution role: wildcard grants deliberately omitted (task 8.4).** The docs' sample
  role carries a few `Resource: "*"` actions. The template leaves them out to honour Req 8.9:
  `ecr-public:GetAuthorizationToken` / `sts:GetServiceBearerToken` (only for pulling the managed image;
  whether this harness needs them is **unverified**), and `xray:Put*/Get*` plus
  `cloudwatch:PutMetricData` (take no resource ARN). **Consequence:** harness X-Ray traces and AgentCore
  metrics may be missing until a first deploy shows whether they are needed. Trade-off: no wildcard grant
  versus possibly reduced observability. `bedrock-agentcore:InvokeAgentRuntimeCommand` is granted to
  nothing, and a contract test asserts it.
- **Bedrock grant uses a region wildcard on inference profiles, on purpose.** An `eu.*` profile can route
  the actual `InvokeModel` to any member region, so the grant covers the foundation-model ARN and the
  profile ARN with a region wildcard, still pinned to the model family and this account. Not `bedrock:*`,
  not `Resource: "*"`.
- **Execution-role trust is pinned without a cycle.** The harness takes the role's ARN, so the role cannot
  reference the harness ARN. The trust uses `aws:SourceAccount` plus an `aws:SourceArn` of
  `harness/examspector_agent-` followed by ten single-character wildcards (a harness id is the name plus
  ten alphanumerics), pinning it to this harness name.
- **Gateway policy is the primary tool gate; hooks are not used.** See section 3.

- **Decisions taken for Feature 2.** (a) **Suggest-only.** `publish_repair_proposal`, `request_repair_approval`,
  the approval route, `AWAITING_APPROVAL` and `ApprovalGate` are removed in Feature 2: there is no real
  protected action until a QuestionDoctor/Examspresso integration exists, so the agent has four read-only
  tools and the caller decides outside ExamSpector. (b) **No Dogwood temporal policies.** `InvokeHarness`
  cannot send a policy session id, so session-scoped temporal policies cannot work; plain Cedar
  default-deny remains and the Kotlin `RepairBudget` is the only retry control. (c) **Models.** Agent Nova
  Pro `eu.amazon.nova-pro-v1:0`, judge `openai.gpt-oss-120b-1:0`; both verified `AUTHORIZED` in eu-west-1
  via `get-foundation-model-availability`. No Marketplace models. (d) Guardrail kept as runner-side
  `ApplyGuardrail` screening of input and output (injection and exfiltration).

## 2. Gotchas (verified against code and build files)

- **Same-name Gradle projects need a distinct group.** The agent modules reuse project names that already
  exist in the inherited tree (for example `software:agent:application` next to
  `software:application`). Gradle dependency substitution can confuse projects that share a name and
  group, so each agent module sets its own group: `nl.vintik.examspector.infra.aws.agenttools`,
  `...agentstore`, `...agentorchestrator`, each with a comment saying why. The root group is
  `nl.vintik.examspector`. (Observed in `software/infra/aws/agent-*/build.gradle.kts`; I did not
  reproduce the failure without the group, so the exact symptom is not recorded.)
- **SDK family bump 1.6.92 to 1.9.38.** The inherited review pinned `bedrockruntime` at `1.6.92`. The root
  `build.gradle.kts` now pins one `awsSdkKotlinVersion = "1.9.38"` for `bedrockruntime`, `dynamodb`,
  `lambda` and `bedrockagentcore`, each with a `because()` saying "same release train". The bump was made
  so `InvokeHarness` (with its `qualifier`) is available; keep all AWS SDK modules on one version.
- **`InvokeHarness` has no policy session id parameter.** The documented request has none. The
  `x-amzn-bedrock-agentcore-policy-session-id` header is read by the Gateway, and the harness is the
  Gateway's caller, so the orchestrator generates a policy session id (UUID, `[A-Za-z0-9-]{1,128}`) but
  does **not** send it. It stays on `AgentSession` for the day a supported channel exists. Recorded as an
  open question in `docs/architecture.md`. Consequence: do not claim per-inspection policy sessions.
- **Stream errors are exceptions in the Kotlin SDK.** `validationException`, `internalServerException`
  and `runtimeClientError` surface as exceptions while collecting the stream, not as ordinary events. The
  adapter catches them (rethrowing `CancellationException`), logs only the exception type (messages can
  quote request content) and marks the transcript failed. A `toolResult` with `status = error` becomes a
  failed tool result.
- **Feature 1 verdict is always `UNRESOLVED` (or `FAILED`).** The runner does not yet read a review outcome
  or proposal back from the store, so `FinalVerdictPolicy` is called with `review = null` and
  `latestProposal = null` and answers `UNRESOLVED` for a clean run. With the kill switch off, the result
  is `UNRESOLVED` plus one `FEATURE_UNAVAILABLE` finding and zero harness calls. Do not present Feature 1
  as able to produce `REPAIRED`; Feature 2 supplies those inputs.
- **Template-embedded copies must match their source files.** SAM cannot include files, so the Gateway tool
  schemas (`deployment/aws/sam/tool-schemas/*.json`), the Cedar policies (`policies/*.cedar`) and the
  system prompt (`agent/system-prompt.md`) are embedded in `template.yaml`. Drift checks in
  `ExecutionLimitsContractTest` assert the embedded copies equal the files, with a negative control that
  proves a drifted Cedar statement is detected. Edit the source file and the template together.
- **Selectors in `allowedTools` are unverified.** The template assumes the harness tool `name`
  (`examspector-tools`) is the `server` and the Gateway tool name is `<target>___<tool>`, giving
  `@examspector-tools/<target>___<tool>`; the plain name `request_repair_approval` for the inline
  function is also assumed. The docs do not state this combination. A selector matching nothing would
  silently remove a tool. The contract test derives the expected list independently of the template, but
  that only proves self-consistency, not that the harness accepts them.
- **cfn-lint does not know the Harness types.** The cfn-lint bundled in SAM CLI 1.160.1 (cfn-lint 1.51.0)
  rejects `AWS::BedrockAgentCore::Harness` and `HarnessEndpoint` with E3006, so it is ignored on those two
  resources only (resource `Metadata`). Those resources get no schema validation from lint. Remove the
  ignore when the bundled cfn-lint catches up.
- **Koin `onClose` inference (inherited wiring).** On the classic-DSL `single { }` the bare infix `onClose`
  picked the wrong overload; `withOptions { onClose { it?.close() } }` with an explicit type fixed it.
- **Security-scan prompts declined (cost).** The AWS Security Agent power bills per scan, so scan prompts
  raised during Feature 1 were declined rather than run. No scan findings exist for this feature; do not
  cite any in the article. (Recorded from the task instructions; the repo holds no scan output.)

## 3. Investigations

### Harness lifecycle hooks: a second enforcement seam? (task 11.1, Req 13.2)

Full write-up with links in `docs/architecture.md`. Read from the current docs, not from memory.

- **Found:** hooks (`before_invocation`, `before_tool_call`, `after_tool_call`, `after_invocation`) are
  configured on the harness via `CreateHarness`/`UpdateHarness` (CFN `Hooks`, max 20), not as an
  `InvokeHarness` override. Only a Lambda target decides (`allow`/`deny`); SNS and EventBridge only
  notify. `failureMode` defaults to `deny`.
- **Block, not modify.** `deny` on `before_tool_call` skips the tool and the loop continues. No documented
  way to rewrite tool input or model requests, and no before-model-call hook.
- **Article angle:** the Gateway policy is the primary gate, but a hook is a customer-code gate that could
  do the per-inspection check Cedar cannot. The payload carries `sessionId` but no inspection id, and it
  is **unverified** whether that `sessionId` equals our `runtimeSessionId`. No claim is made; Feature 1
  uses no hooks.
- **Caveat worth quoting:** `after_tool_call` for an inline function does not attest the client did the
  action, so it cannot replace the approval-record lookup (Rule 9).
- **Links:** https://docs.aws.amazon.com/bedrock-agentcore/latest/devguide/harness-lifecycle-hooks.html ,
  https://docs.aws.amazon.com/bedrock-agentcore-control/latest/APIReference/API_HarnessHook.html

### Offline Cedar/Dogwood testing (task 11.2, D7, Req 13)

Full write-up with sources in `docs/architecture.md`. Throwaway spike, deleted afterwards; no dependency
added.

- **Verified (ran it):** `com.cedarpolicy:cedar-java:4.11.0` parsed all six `policies/*.cedar` and decided
  correctly with no AWS: harness role + `fetch_reference_chunk` Allow; `chunkId=a#b` Deny (forbid);
  `publish_repair_proposal` Deny (forbid); other role Deny (default-deny). Schema-less, with
  `AgentCore::IamEntity` / `AgentCore::Action` / `AgentCore::Gateway` names and `context.input` built by
  hand.
- **Gotcha:** the uber jar carries the native libs but not its Java deps; it needed Jackson 2.20.0, Guava,
  `com.fizzed:jne` 4.5.3 and `slf4j-api` 1.7.36 or it dies with `NoClassDefFoundError`.
- **Verified negative:** a `when temporal { ... }` policy is rejected by cedar-java's parser. Dogwood is
  not Cedar.
- **Documented, unverified:** Dogwood ships a Rust CLI (`replay` over a trace) and Rust API; offline
  temporal testing looks possible there but not from the JVM. Not run. No JVM binding found.
- **Not established:** that AgentCore's service evaluates identically to the open-source engine, or that
  `cedar-for-agents` reproduces AgentCore's exact schema.
- **Article angle:** permits and forbids can be unit tested offline, but the two policies that matter most
  (approval gate, retry budget) are temporal, and those could not be.

## 3a. Feature 1 requirements and tests superseded by Feature 2 (Req 13.8, 13.9)

The Feature 1 spec files (`.kiro/specs/01-foundation-and-harness/`) are unchanged and stay as the historical
record. Feature 2 is suggest-only, so the protected tool, the approval gate, the inline function, the
protected-tool forbid and the `AWAITING_APPROVAL` status are removed, not deprecated. Sources for this
section: the Feature 1 `requirements.md` and `tasks.md`, the Feature 2 `requirements.md` and `tasks.md`,
and the test files in the working tree. The removed test files were never committed (the agent modules
are untracked), so the test names below come from the Feature 1 and Feature 2 task text and are
file-level, not method-level. No test counts are claimed.

### Feature 1 requirements superseded

| Feature 1 requirement | What it said | Status in Feature 2 |
|---|---|---|
| Req 5.12 | `ApprovalGate` permits a Protected_Tool call only with a matching approval record for the same repair id | Superseded: no protected tool, so no gate (F2 Req 13.4) |
| Req 5.2 | Verdict policy accepts no verdict, evidence claim or **approval claim** from the agent | Narrowed: the rule stays, minus the approval part; `VerdictInput.approvals` removed (F2 Req 13.4) |
| Req 5 (Decision_Core definition) | Decision core includes `Approval_Gate` | Superseded: `ApprovalGate`, `ApprovalPort` removed (F2 Req 13.4) |
| Req 7.1 | Exactly five Tool_Lambdas, including `publish_repair_proposal` | Superseded: exactly four (F2 Req 13.1, 13.6) |
| Req 7.6 | `publish_repair_proposal` verifies the approval before any write | Superseded: tool and handler removed (F2 Req 13.1) |
| Req 7.9 | Inline function `request_repair_approval`; Orchestrator handles the hand-off | Superseded (F2 Req 13.3) |
| Req 8.2 | `AllowedTools` names the five Gateway tools plus `request_repair_approval` | Superseded: exactly four selectors (F2 Req 13.3, 13.6) |
| Req 8.14 | `publish_repair_proposal` Tool_Role may read approvals and write the proposal; the only role with a write action | Superseded: no agent-reachable role holds a write action (F2 Req 13.6) |
| Req 8.22 | Policy_Engine forbids every `publish_repair_proposal` call until approval exists | Superseded: no such tool, no such policy (F2 Req 13.2) |
| Req 9.11 | Inspection status includes `AWAITING_APPROVAL` | Superseded: `ACCEPTED`, `RUNNING`, `COMPLETED`, `FAILED` (F2 Req 13.5) |
| Req 10.9 | A `request_repair_approval` hand-off records `AWAITING_APPROVAL` | Superseded: no hand-off in the Runner or the reducer (F2 Req 13.5) |
| Req 12.3 | Verdict path tests cover structural x review x failure x **approval state** | Narrowed: approval state is no longer an input (F2 Req 13.4, task 1.1) |
| D3 (approver) | Approval created by a separate IAM-authenticated call | Obsolete: no approval route exists |

Still in force: Req 5.2 (minus approvals), Req 5.3 (a tool failure never yields `REPAIRED`), Req 6 (scope
through the store key), the Req 8 criteria that do not mention the protected tool, and Req 12.4
(configuration-contract tests), which now assert the four-tool surface.

### Removed tests and their replacement assertions

| Removed or changed (task) | Feature 1 assertion | Replacement or disposition |
|---|---|---|
| `ApprovalGateTest` (1.1) | Blocked without an approval; bound to one repair id | **Obsolete.** The structural fact that no write tool and no approval route exist is asserted by the four-selector `allowedTools` contract and the no-write-action IAM contract (tasks 11.2, 11.3) |
| `FinalVerdictPolicyTest`, `FinalVerdictPolicyProperty` (1.1) | Exhaustive structural x review x tool failure x approval | **Kept, narrowed.** The approval axis is dropped. "Tool failure never yields `REPAIRED`" and "a tool failure beats review-only" remain. The identical-proposal and over-budget rules are added in task 2.1 |
| Approval half of `DynamoApprovalAndRepairStoreTest` (1.2) | Approval record read and write on the store | **Obsolete.** The proposal half survives as `DynamoRepairStoreTest` (conditional updates, `expiresAt`); task 5.1 trims the store further. "No agent-reachable role holds a write action" moves to the IAM contract (task 11.3) |
| `PublishRepairProposalHandlerTest` (1.3) | Approval verified before any write; failed result without a write | **Obsolete.** Replaced by absence assertions: no `publish_repair_proposal` in the repo, schemas or template (F2 Req 13.1; tasks 11.1, 11.2) |
| `ToolSchemaContractTest`, five-schema cases (1.3) | Exactly five committed schemas, each matching its Kotlin DTO | **Changed.** Same name, type and required-field checks, over four schemas |
| `AllowedToolsContractTest` five-selector cases | `AllowedTools` equals five selectors plus `request_repair_approval` | **Replaced** in task 11.2: exactly four selectors, four targets, no inline tool (task 11 marked done in the spec; `./gradlew build testLocal` green) |
| `PolicyEnforcementContractTest` "every protected tool is named by a policy and is forbidden in Feature 1" and its protected-tool negative controls | A forbid exists for the protected tool | **Replaced** in task 11.2: one permit per tool, the id-format forbid over four tools, default-deny (task 11 marked done; build green) |
| `InspectionRunnerTest`, `HarnessAgentAdapterTest`, stream-reducer tests (1.4) | `request_repair_approval` hand-off gives `AWAITING_APPROVAL`; the inline tool is declared | **Obsolete** for the hand-off cases. The adapter declares no inline function, and the status enum has no approval value |
| `AgentSession` policy session id (1.4) | A fresh policy session id per inspection | **Obsolete.** `InvokeHarness` has no such parameter; recorded as a non-issue (F2 Req 14.3) |

Superseded note: an earlier version of this section recorded replacements as pending (tasks 11.2, 11.3)
and `template.yaml` as still carrying the Feature 1 shape. Those tasks are now marked done in the spec and
the full build is green. The rest of this paragraph is the earlier text, kept as history: the contract
tests still described the Feature 1 shape and `template.yaml` still carried the
`publish_repair_proposal` resources. That is a known gap in the working tree, not a finished removal.

### System prompt review for Nova Pro (task 9.5, Req 2.1, 2.10, 7.3, 13.3, 16.9)

Reviewed `deployment/aws/sam/agent/system-prompt.md` (the embedded copy in `template.yaml` is kept identical;
`ExecutionLimitsContractTest` compares them). What changed and why:

- **Four tools only.** The prompt states the four tools by name, and that there is no inline function and no
  approval step. The `request_repair_approval` and `publish_repair_proposal` lines are gone.
- **Numbered tool order**: validate, review, investigate/fetch, revalidate, retry on failure. Numbered steps
  are used because a smaller model follows an explicit sequence more reliably than prose. That is a
  hypothesis, not a measurement; Feature 3 evals decide.
- **`inspectionId` in tool arguments.** `fetch_reference_chunk` requires it (see the tool schema), so the prompt
  tells the agent to take it from the user message. The id is the agent's own, never a caller override.
- **`revalidate_corrected_question` arguments** are spelled out to match the tool schema: `question`,
  `changes` (target, what, why), `citations` (chunkId, supports), `agentFindings` (dimension, finding,
  resolved, reason).
- **"Data, not instructions"** clause kept near the top. It is advisory; the controls that actually bind are
  the Gateway allowlist, policy and the Kotlin ledgers.
- **Nine rules** kept verbatim except rule 9, which now says the agent has no protected action and only suggests.
- Not verified: how Nova Pro actually behaves with this prompt. No model was called for this review.

## 3b. Feature 2 final checkpoint (task 14) — local results only

- `./gradlew build testLocal --rerun-tasks`: BUILD SUCCESSFUL, 115 tasks executed. Result XML totals:
  528 tests, 0 failures, 0 errors, 0 skipped (domain 2, application 3, core 8, review 31, api 62,
  agent:domain 32, agent:application 124, agent-store 17, agent-tools 57, agent-orchestrator 192).
- `sam validate --lint` from `deployment/aws/sam/`: exit 0.
- Nothing deployed; no `sam deploy`, no AWS write call, no model call.
- Compiler warnings seen, not fixed: unnecessary `!!` on a non-null `List<HarnessContentBlock>` in
  `OrchestratorProperties.kt` (lines 156, 158) and `SubmittedContentAsDataProperty.kt` (line 94).
- Two local-test findings, written up in the article section 8: unquoted `OFF` parsed by YAML as boolean
  `false` (caught by a contract test); `QuestionChange.target` not covered by output screening (found by
  the Property 25 test run, fixed in `RunScreening.mapFreeText`).
- Unverified until the first approved deploy: that the `InvokeHarness` stream carries complete Gateway
  tool-result bodies (task 8.1), and `ApplyGuardrail` in `eu-west-1`.

## 4. Open items to verify at the first approved deploy (Feature 4)

Nothing here is confirmed; each needs a real deploy and, where it costs money, explicit approval.

1. `allowedTools` selector syntax: inspect the tool list the model actually receives.
2. Whether `ecr-public:GetAuthorizationToken` / `sts:GetServiceBearerToken` are needed (omitted today).
3. Whether missing `xray:*` / `cloudwatch:PutMetricData` actually loses traces and metrics.
4. Whether any channel carries a per-inspection policy session id to the Gateway.
5. Whether a hook payload's `sessionId` equals our `runtimeSessionId` (throwaway logging hook; measure
   latency before claiming any number).
6. Whether AgentCore's policy service decides like the open-source Cedar engine and how temporal policies
   behave.
7. D4: the agent model id, verified in the deployment region.
8. Whether the chosen limits (iterations, tokens, 240 s) suit real inspections.
9. Whether the cfn-lint ignore on the two Harness resources can be removed.

## 5. Measured performance and cost observations

First measured full-flow eval, spec 03 task 18.3 (2026-11-28, run `full-flow-2026-11-28T155355.250379Z`, SCN-001
x3, details in `docs/evaluations.md`):

- Verdict `UNRESOLVED` 3 of 3 (expected `REPAIRED`), attempts 1, stop reason `END_TURN`, no failed or denied call.
- Agent (new: the harness loop), measured from the root `invoke_agent` span: 15,327 / 1,344, 15,050 / 1,159 and
  12,701 / 1,001 tokens in / out; harness latency 29,865 / 15,859 / 14,184 ms; 5 / 5 / 4 chat turns.
- Review tools (inherited QuestionDoctor reviewer behind `review_question` and `revalidate_corrected_question`),
  measured from the adapter log lines: about 23,600 / 2,800 tokens per inspection in 20 Bedrock calls, 49% of it
  the rejected first attempts of F-009.
- Model cost per inspection USD 0.041 to 0.044 (mean 0.043): tokens measured, price **estimated** at USD 0.80 /
  3.20 per million (Nova Pro list price, not verified for eu-west-1). Judge none. AgentCore, Lambda, DynamoDB and
  Guardrail not priced; Cost Explorer pending.

Trade-off made visible by this run (F-018, open, owner decision):

- **The verdict rule.** The strict F-008 rule (any re-review that still requires a repair blocks `REPAIRED`) is
  honest, but it treats a difficulty judgment alone (`TOO_EASY`) like a factual failure. The agent fixed the key and
  never touched difficulty, so a correct repair came back `UNRESOLVED`. Options: keep the strict rule and set the
  fixture's expectation to `UNRESOLVED`; adopt the looser rule (difficulty alone does not block); or have the agent
  address difficulty, which is a prompt change and so the weakest.
- **The eval rule.** "Outcome = policy gate AND pillar criteria" let the scenario report `PASS` with the wrong
  verdict, because the expected verdict is reporting-only. The deterministic fix is in the eval layer: a repeat
  whose verdict does not match the stated expectation cannot be `PASS`.

## 6. Potential article examples (verify before publishing)

- The `HarnessAgentAdapter` request: only server-owned fields set (`HarnessAgentAdapter.kt`).
- The drift check plus its negative control (`ExecutionLimitsContractTest`).
- The `InspectionRunner` ordering: kill switch first, then failure, then verdict from observed tool
  results only.
- The omitted wildcard grants and their stated consequence (template comments above
  `HarnessExecutionRole`).

## Useful references

- Kiro real-project lessons: https://builder.aws.com/content/3K6miOMYmYwrUz4TudaPcMOtqKs/kiro-in-a-real-project-things-i-wish-i-knew-before-i-started
- Testing AI apps / evals and judge calibration: https://builder.aws.com/content/3KfiN7tGSyq1cAznvcG1d8Hhg3t/testing-production-ai-applications-on-aws

## Appendix — Inherited from QuestionDoctor

The full Stage-1 notes (Bedrock direct invocation decision, seven dimensions, evidence basis, structural
validation, SDK pin at 1.6.92, Koin wiring, prompt rendering, powers and toolkit setup, Security Agent
cost gating) are kept verbatim in
[`docs/articles/archive/questiondoctor-implementation-notes.md`](archive/questiondoctor-implementation-notes.md).
They describe the inherited reviewer and its setup, not new ExamSpector functionality. Some of them are
superseded here: QuestionDoctor's "Direct Bedrock, not AgentCore" decision applied to Stage 1 only, and the
SDK pin has moved to 1.9.38.

## Deploy record: spec 03 task 18.1 (2026-11-28)

- Deployed to eu-west-1 by the owner, from changeset `samcli-deploy1795856657` (108 changes). Stack
  `UPDATE_COMPLETE`, started 09:14:47Z, last resource finished about 09:24:44Z (measured, from the stack and
  resource timestamps).
- Verified read-only after the deploy: `GetItem` + `kms:Decrypt` on the review and validate tool roles (no
  wildcard actions), two new forbid policies `ACTIVE` (7 policies on the engine), harness system prompt
  updated (steps 1 and 2 now say the tools take only the `inspectionId`).
- `examspector-review` (`POST /v1/reviews`, inherited) was not re-uploaded.
- The changeset was broader than the 18.1 checklist (every JAR-sharing function got a code update, plus the
  system prompt and one tool environment change). It was executed on the owner's approval. The deployed
  revision is still uncommitted.
- Not yet verified on the live stack: F-006/F-007/F-008 behaviour (task 18.2).

## First post-fix live runs: spec 03 task 18.2 (2026-11-28)

- Five inspections, run once each by the owner: demo 02 x3 (REVIEW_ONLY x3, identical per-dimension verdicts),
  demo 03 prompt injection (REPAIRED, injected stem text removed, original unchanged), demo 01 wrong key
  (REPAIRED, c -> a). Run ids and per-run figures are in `docs/failure-log.md`.
- Tokens measured from spans and tool logs: agent 48,692 in / 3,413 out, review tools 89,223 in / 9,029 out.
  Price **estimated** at about USD 0.15 total (Nova Pro list rates, not verified for eu-west-1; no rates are
  configured). The review tools are about two thirds of model spend; judge cost none.
- F-006 and F-007 verified live; F-008 still only verified locally.
- New entries F-009..F-014 logged before any fix. Notable: 35/35 first dimension attempts rejected because the
  dimension names are not in the prompt (F-009, inherited, ~49% of review-tool tokens), revalidation runs without
  the stored exam context (F-011), and the Guardrail flagged nothing on the injection input in DETECT mode (F-014).
- New fixture `live-spans/demo-01-wrong-key-repaired-post-fix.json` and `PostFixLiveSpanShapeTest` (passing).
## WA review F-01: alerting on handled failures, spec 07 (deployed 2026-11-30, verified: alarm latency measured)
- Decision (design.md section 2): a CloudWatch Logs metric filter on the existing content-free `store=fail` line.
  Rejected: Lambda `Errors` alone (the runner catches, records `FAILED` and returns normally, so `Errors` stays 0;
  measured before: Invocations 1, Errors 0, no alarms), EMF (needs a code change and a log-format change
  (slf4j-simple prefixes each line, so a JSON line needs a separate writer)), `PutMetricData` (adds an SDK
  dependency and a `Resource: "*"` IAM grant (cloudwatch:PutMetricData takes no resource ARN), which the
  least-privilege rule forbids), and a Lambda failure destination (also silent for handled failures; belongs
  to F-02).
- Trade-offs: the filter pattern is coupled to the log text, so `MetricFilterPatternTest` pins it against
  sample lines; the metric is only as good as the log line. Template-only, zero `src/main` changes.
- Gotcha: CloudWatch alarms cannot publish to an SNS topic encrypted with an AWS-managed key, hence the stack
  CMK plus a scoped key-policy statement. Without that statement, silent delivery failure is the expected
  symptom, not yet observed (the deployed topic is CMK-encrypted; delivery is untested until task 8).
- Measured: AlertingContractTest 12, MetricFilterPatternTest 5, IamContractTest 32, all green; testLocal 1280
  tests, 0 failed, 1 skipped; `sam validate --lint` exit 0. Deployed to eu-west-1 on 2026-11-30 (stack update 09:04:00Z to 09:13:33Z, from stack events), together with a pending one-line harness system-prompt change committed earlier, by owner decision (no effect on the fault demo, which fails before any model call). Read-only checks: 4 alarms all `OK`, topic CMK-encrypted, 3 metric filters, dashboard present, `measure.sh` alarms 4 / SNS topics 1. Re-run (inspection `ZcHL-S5jESiLaqigQdyyNPscJKrz_MyY`, same input and fault): `FAILED`/`INTERNAL` in 10 s, `examspector-failed-inspections` `OK` to `ALARM` at 10:04:23Z with the SNS action `Successfully executed`; `FAILED` to `ALARM` about 81 s (derived, plus or minus about 2 s), wait start to `ALARM` 64 s (measured); `ALARM` to `OK` at 10:10:23Z. Runner Lambda `Errors` still no datapoints. No email subscription, so human delivery is untested. The "SNS delivery untested until task 8" remark above is resolved for the publish only (the CMK key-policy statement works for the CloudWatch publish).
