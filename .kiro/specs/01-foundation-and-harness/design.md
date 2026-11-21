# Design Document

## Overview

Feature 1 builds the **foundation of the target architecture**: an independently identifiable
ExamSpector, the agent's deterministic decision core, its tool surface, and the agent boundary
declared as infrastructure. It adds no agent behaviour; Feature 2 does that.

The inherited code is already a plain AWS serverless application (API Gateway → Lambda → Bedrock
Converse, deployed with SAM, no agent framework). It is **kept and renamed, not rewritten**. The agent
layer is new code, added as separate modules on top of it.

The principle that shapes every component: **the agent proposes, the application decides.** The
AgentCore Managed Harness runs the loop and chooses tools. Every mandatory outcome — the verdict,
which evidence counts, whether an approval exists — is computed by pure Kotlin from tool results,
never read from the agent's prose.

Inputs this design is built on:

- `#[[file:requirements.md]]` — the 17 requirements this design satisfies
- `#[[file:../../../docs/architecture.md]]` — the target architecture (to be corrected per Req 13)
- `#[[file:../../../docs/agent-policies.md]]` — the rule set
- `#[[file:../../../docs/testing.md]]` — the six pillars and three layers

### What is verified, and what is not

| Fact | Status |
|---|---|
| Existing code uses no agent framework; Koin is DI only | Verified by import and dependency scan |
| eu-west-1 has Harness, Gateway, Policy, temporal policies, Evaluations, Observability | Verified against the AgentCore regions page |
| All needed AgentCore resources exist in CloudFormation | Verified against the CFN reference index |
| Harness `CreateHarness` field shapes (`bedrockModelConfig`, `allowedTools`, `memory`, limits) | Verified against the API shape reference |
| Omitting model / system prompt / truncation yields changeable service defaults | Verified against the harness models page |
| API Gateway default integration timeout is 29 s; raising it needs a quota change | Verified against AWS re:Post knowledge-center articles |
| **CFN property names for `Harness`, `Gateway`, `GatewayTarget`, `PolicyEngine`, `Policy`** | **Not verified** — each resource is checked against its CFN reference page before it is written |
| **The event shape a Gateway Lambda target receives** | **Not verified** — resolved before the tool handlers are written |
| **Whether the Gateway can bind a tool call to an Inspection** | **Unknown** — Requirement 13.1 |
| **Whether Cedar/Dogwood can be evaluated offline on the JVM** | **Unknown** — Requirement 13.3 |

## Architecture

```mermaid
flowchart TB
    Caller[Caller - SigV4]
    APIGW[API Gateway REST - AWS_IAM]
    REV[examspector-review<br/>inherited, unchanged]
    IAPI[examspector-inspection-api<br/>accept + read]
    RUN[examspector-inspection-runner<br/>Orchestrator_Role]
    DDB[(examspector-inspections<br/>DynamoDB, KMS, TTL)]
    HAR[AgentCore Harness<br/>explicit model, prompt, limits<br/>memory disabled]
    GW[AgentCore Gateway<br/>AWS_IAM]
    PE[Policy Engine - ENFORCE]
    T1[tool: review_question]
    T2[tool: validate_question_structure]
    T3[tool: fetch_reference_chunk]
    T4[tool: revalidate_corrected_question]
    T5[tool: publish_repair_proposal]
    BR[Amazon Bedrock]
    CW[CloudWatch Logs + spans<br/>KMS, retention]

    Caller -->|POST /v1/reviews| APIGW --> REV --> BR
    Caller -->|POST, GET /v1/inspections| APIGW --> IAPI
    IAPI -->|write Inspection + chunks| DDB
    IAPI -->|async invoke| RUN
    RUN -->|InvokeHarness| HAR
    RUN -->|read/write status, report| DDB
    HAR -->|model calls| BR
    HAR -->|tool calls only| GW --> PE
    PE --> T1 & T2 & T3 & T4 & T5
    T1 --> BR
    T4 --> BR
    T3 -->|GetItem only| DDB
    T5 -->|read approval, write proposal| DDB
    HAR -.-> CW
    GW -.-> CW
```

### Request flow

1. `POST /v1/inspections` reaches `examspector-inspection-api`. It validates the request **before
   anything is persisted**, strips every Harness_Override field (Req 10.2), generates an
   Inspection_Id (Req 6.1), writes the Inspection and its Reference_Chunks (Req 6.2), invokes the
   runner **asynchronously** (`InvocationType=Event`), and returns `202` with the Inspection_Id
   (Req 9.1).
2. `examspector-inspection-runner` loads the Inspection, generates a fresh `runtimeSessionId` and
   policy session id (Req 10.3, 10.4), and calls `InvokeHarness` with **only** server-owned
   configuration. Question content travels in the user message as structured JSON, never in the
   system prompt (Req 10.5).
3. The Harness calls tools through the Gateway. The Policy Engine evaluates each call; allowed calls
   reach a Tool_Lambda.
4. The runner consumes the response stream, collects the Tool_Results it observes, asks the
   Decision_Core for the Repair_Verdict (Req 5.2), and writes status and report.
5. `GET /v1/inspections/{id}` returns the status, and the report once finished (Req 9.3, 9.4).

**Why async rather than a raised timeout (Correction B).** The inherited review alone fans out to up
to seven model calls; an agent run adds tool calls and model turns on top. Raising API Gateway's
integration timeout requires an account-level quota change, which can lower the account throttle
quota — a cost to every API in the account. The async split costs one extra Lambda and one async
invocation permission, and keeps the REST contract (Req 9.6).

**Why a Lambda async invoke rather than SQS or Step Functions.** It is the smallest thing that works:
no queue, no state machine, built-in retry and on-failure destination. Lambda's own async retries are
**disabled** (`MaximumRetryAttempts: 0`, Req 9.9, 9.10) so a failed run is never silently re-executed against the
model; a failure is recorded as `FAILED` and surfaces through `GET`.

### Why per-inspection scope lives in the tool and the store (Correction A)

A Cedar or Dogwood policy sees the principal, the action, the gateway and the tool-call input. It
cannot see a set the application holds per request, so "is this chunk in *this* inspection's scope"
is not a policy question unless the binding reaches the policy through a channel the agent cannot
forge. The Harness calls the Gateway as a single principal (its Execution_Role) for every
Inspection, so the principal does not identify the Inspection either.

Design:

- **Primary control — the store key.** Reference_Chunks are stored under the composite key
  `(INSPECTION#<id>, CHUNK#<chunkId>)`. `fetch_reference_chunk` reads by exactly that key with
  `GetItem` and nothing else (Req 6.3, 6.5). A chunk from another Inspection is reachable only by
  knowing that Inspection's id, which carries ≥128 bits of randomness and is never given to the agent
  except its own (Req 6.1, 6.6).
- **Policy — static constraints.** Tool names, which tools are protected, and argument formats
  (Req 6.7).
- **Binding upgrade (Req 6.8–6.10).** The Requirement 13.1 investigation establishes whether a per-Inspection value can reach
  the Gateway outside the agent's control — candidates are the policy session header and the
  Gateway's request-interception features. If one exists, tools use it in preference to the
  agent-supplied id. If none exists, Requirement 6.9 asks for the binding to be enforced by the
  Policy Engine; **that is only implementable if some per-Inspection value reaches the policy
  outside the agent's control**, so the investigation must establish which input that is before any
  policy is written (Req 6.10). The store-keyed check stays in force either way (Req 6.11).

## Components and Interfaces

### Module layout

```
software/
├── domain/                          INHERITED  review model + structural rules
├── application/                     INHERITED  ReviewQuestionUseCase, AiReviewPort
├── agent/
│   ├── domain/                      NEW        repair model
│   └── application/                 NEW        Decision_Core + agent ports
└── infra/aws/
    ├── core/                        INHERITED  config, kill switches, Koin bootstrap
    ├── review/                      INHERITED  BedrockReviewAdapter + prompts
    ├── api/                         INHERITED  /v1/reviews handler
    ├── agent-store/                 NEW        DynamoDB Inspection_Store adapter
    ├── agent-tools/                 NEW        five Tool_Lambda handlers
    └── agent-orchestrator/          NEW        inspection API + runner handlers
```

Dependency direction (Req 17.1–17.3):

```
domain ← application ← infra:aws:core ← infra:aws:review ← infra:aws:api
   ↑          ↑              ↑                  ↑
agent:domain ← agent:application ← infra:aws:agent-store ← infra:aws:agent-tools
                                                         ← infra:aws:agent-orchestrator
```

Agent modules may depend on inherited modules; inherited modules never depend on agent modules. The
DynamoDB client lives only in `infra:aws:agent-store`, so the inherited no-persistence test on
`infra:aws:api` stays meaningful (Req 3.6, 3.7).

### Repair domain model — `software:agent:domain` (Req 4)

```kotlin
@Serializable
data class ProposedQuestion(
    val stem: String,
    val options: List<ProposedOption>,   // require(options.size >= 2)
    val format: QuestionFormat,          // reused from software:domain
) { init { require(stem.isNotBlank()); require(options.size >= MIN_OPTIONS) } }

@Serializable
data class ProposedOption(
    val id: String,
    val text: String,
    val isCorrect: Boolean,
    val explanation: String,             // required, unlike the inherited QuestionOption
)

@Serializable data class EvidenceCitation(val chunkId: String, val supports: String)

@Serializable data class QuestionChange(val target: String, val what: String, val why: String)
@Serializable data class QuestionDiff(val changes: List<QuestionChange>)

@Serializable
data class Finding(val dimension: ReviewDimension?, val finding: String, val resolved: Boolean,
                   val reason: String)

@Serializable
data class RevalidationResult(val structural: StructuralOutcome, val review: ReviewReport?,
                              val complete: Boolean)

@Serializable
data class RepairProposal(val proposalId: String, val question: ProposedQuestion,
                          val diff: QuestionDiff, val citations: List<EvidenceCitation>,
                          val revalidation: RevalidationResult?)

@Serializable enum class RepairVerdict { REPAIRED, UNRESOLVED, REVIEW_ONLY }
```

`explanation` is non-nullable on `ProposedOption` — the type itself makes a partial patch
unrepresentable (Req 4.2). `StructuralOutcome` is a serializable mirror of the inherited
`StructuralValidation`, so the inherited type is not modified.

### Decision_Core — `software:agent:application` (Req 5)

Every component is a pure function or immutable value: no I/O, no clock, no randomness. Inputs are
**Tool_Results observed by the runner**, never the agent's claims.

```kotlin
sealed interface ToolResult {
    val tool: ToolName
    data class Succeeded(override val tool: ToolName, val payload: ToolPayload) : ToolResult
    data class Failed(override val tool: ToolName, val reason: FailureReason) : ToolResult
    data class Denied(override val tool: ToolName) : ToolResult        // policy denial
}

class ReviewScope(private val chunkIds: Set<ChunkId>) {
    fun contains(id: ChunkId): Boolean = id in chunkIds                          // Req 5.13
}

data class RepairBudget(val maxAttempts: Int, val attemptsMade: Int) {
    init { require(maxAttempts >= 0 && attemptsMade >= 0) }
    val permitsAnother: Boolean get() = attemptsMade < maxAttempts               // Req 5.7
    fun consume(): RepairBudget { check(permitsAnother); return copy(attemptsMade = attemptsMade + 1) }
}

object RepairDecision {
    fun decide(report: ReviewReport): RepairPath                                  // Req 5.6
}   // REVIEW_ONLY when no assessment is FAIL, CONCERNS, TOO_EASY or TOO_DIFFICULT

class EvidenceLedger private constructor(val retrieved: Set<ChunkId>) {
    companion object { fun from(results: List<ToolResult>): EvidenceLedger }    // Req 5.9
    fun filter(proposal: RepairProposal): Filtered                                // Req 5.10, 5.11
}

object RevalidationGate {
    fun admits(p: RepairProposal): Boolean =
        p.revalidation?.complete == true &&                                       // Req 5.5
            p.revalidation.structural == StructuralOutcome.Valid
}

class ApprovalGate(private val approvals: Set<ProposalId>) {
    fun permits(proposalId: ProposalId): Boolean = proposalId in approvals       // Req 5.12
}

object FinalVerdictPolicy {
    fun decide(input: VerdictInput): VerdictOutcome                               // Req 5.2–5.8
}
```

`FinalVerdictPolicy` rules, in order — the first that matches decides:

| # | Condition | Verdict |
|---|---|---|
| 1 | Any `ToolResult.Failed` or `ToolResult.Denied` in the Inspection | `UNRESOLVED` |
| 2 | Inherited review was structurally rejected or did not complete | `UNRESOLVED` |
| 3 | `RepairDecision` says no repair needed | `REVIEW_ONLY` |
| 4 | No proposal, or `RevalidationGate` rejects the latest proposal | `UNRESOLVED` |
| 5 | Latest proposal's structural outcome has any violation | `UNRESOLVED` |
| 6 | Otherwise | `REPAIRED` |

Rule 1 is deliberately strict: a tool failure anywhere makes `REPAIRED` unreachable (Req 5.3). Every
`UNRESOLVED` outcome carries the Finding_Ledger's unresolved Findings (Req 5.8). There is no input
through which an agent claim reaches this function (Req 5.2) — `VerdictInput` is built from
`List<ToolResult>`, the stored `RepairProposal`, and the approval set.

### Agent ports — `software:agent:application`

```kotlin
interface InspectionStorePort {
    suspend fun create(inspection: Inspection, chunks: List<ReferenceChunk>)
    suspend fun chunk(inspectionId: InspectionId, chunkId: ChunkId): ReferenceChunk?
    suspend fun status(inspectionId: InspectionId): InspectionStatus?
    suspend fun complete(inspectionId: InspectionId, outcome: VerdictOutcome)
    suspend fun fail(inspectionId: InspectionId, reason: FailureReason)
    suspend fun approval(inspectionId: InspectionId, proposalId: ProposalId): ApprovalRecord?
    suspend fun saveProposal(inspectionId: InspectionId, proposal: RepairProposal)
}

interface AgentPort {
    suspend fun run(session: AgentSession, request: AgentRequest): AgentTranscript
}
```

`AgentTranscript` is the runner's record of what it actually observed in the stream: the ordered tool
calls, their results, and the stop reason. It is the input to `FinalVerdictPolicy`.

### Inspection_Store — `software:infra:aws:agent-store` (Req 6, D2)

One DynamoDB table, `examspector-inspections`, on-demand billing, KMS encryption with the stack's
customer-managed key, TTL attribute `expiresAt` (Req 6.12–6.14).

| Item | `pk` | `sk` | Attributes |
|---|---|---|---|
| Inspection | `INSPECTION#<id>` | `META` | status, createdAt, question, examContext, chunkIds, expiresAt |
| Reference chunk | `INSPECTION#<id>` | `CHUNK#<chunkId>` | text, source, expiresAt |
| Report | `INSPECTION#<id>` | `REPORT` | verdict, findings, proposal, expiresAt |
| Proposal | `INSPECTION#<id>` | `PROPOSAL#<proposalId>` | proposal, expiresAt |
| Approval | `INSPECTION#<id>` | `APPROVAL#<proposalId>` | approvedBy, approvedAt, expiresAt |

`fetch_reference_chunk` performs exactly one `GetItem` on `(INSPECTION#<id>, CHUNK#<chunkId>)`. There
is no `Query` or `Scan` permission on its role, so it cannot enumerate (Req 6.5). An item that does
not exist is indistinguishable from one that is out of scope, and both return the same fixed
content-free failure (Req 6.4, 6.15).

IAM cannot confine a role to one Inspection's partition: each Tool_Role is shared by every
Inspection, so a `dynamodb:LeadingKeys` condition has no per-Inspection value to compare against.
Isolation therefore rests on the unguessable key and on `GetItem`-only access, not on IAM
conditions. The updated `docs/architecture.md` states this plainly rather than implying more.

### Tool_Lambdas — `software:infra:aws:agent-tools` (Req 7)

One Lambda per tool, each with its own role (Req 8.12). A shared `ToolHandler<I, O>` base does the
part every tool must do identically:

```kotlin
abstract class ToolHandler<I : Any, O : Any>(private val input: KSerializer<I>) {
    fun handle(event: Map<String, Any?>): Map<String, Any?> =
        runCatching { decode(event) }
            .fold(
                onSuccess = { args -> execute(args) },
                onFailure = { ToolResponse.failed(FailureReason.INVALID_ARGUMENTS) },  // Req 7.4
            )
            .let { result -> runCatching { encode(result) }
                .getOrElse { encode(ToolResponse.failed(FailureReason.INTERNAL)) } }   // Req 7.5
    protected abstract fun execute(args: I): ToolResponse<O>
}
```

| Tool | Delegates to | Model call | Store access |
|---|---|---|---|
| `validate_question_structure` | inherited `QuestionStructure.validate` | no | none |
| `review_question` | inherited `ReviewQuestionUseCase` | yes | none |
| `fetch_reference_chunk` | `InspectionStorePort.chunk` | no | `GetItem` |
| `revalidate_corrected_question` | `QuestionStructure` + `ReviewQuestionUseCase` on the proposal | yes | none |
| `publish_repair_proposal` | `ApprovalGate`, then `saveProposal` | no | `GetItem` approval, `PutItem` proposal |

`revalidate_corrected_question` converts a `ProposedQuestion` to the inherited
`QuestionUnderReview` and runs the inherited pipeline unchanged. It returns `complete = false` if any
dimension came back `INSUFFICIENT_BASIS` for a non-content reason, so an incomplete revalidation is
rejected by `RevalidationGate` (Req 5.5).

`publish_repair_proposal` checks the approval **before** any write and writes nothing on failure
(Req 7.6). In Feature 1 no approval can exist, so it always returns the denial — which is exactly what
the contract test asserts.

**Tool schemas (Req 7.7, 7.8).** Each tool's MCP input schema is **generated from its Kotlin input
type's serial descriptor** at build time into `deployment/aws/sam/tool-schemas/<tool>.json`, and the
SAM `GatewayTarget` references the generated file. A contract test regenerates the schema and fails
if the committed file differs. Generation, rather than hand-writing, makes schema/DTO drift
impossible instead of merely detectable.

**Logging (Req 7.10, 7.11).** Tools log `inspectionId`, tool name, result status and latency only.
The inherited `ContentFreeLoggingProperties` approach — generate content, run the handler, assert the
captured log contains none of it — is applied to each tool.

### Orchestrator — `software:infra:aws:agent-orchestrator` (Req 9, 10)

**`InspectionApiHandler`** — `POST` and `GET /v1/inspections`. Validation reuses the inherited
`ReviewRequestValidator` for the question part and adds bounds for chunks (count, size, unique ids,
non-blank text). Request decoding uses a DTO that **does not declare** any Harness_Override field,
with `ignoreUnknownKeys = true`, so an override is dropped by construction and cannot be forwarded
(Req 10.2). A property test sends every Harness_Override name with random values and asserts the
runner's `AgentRequest` is identical to the one built without them.

**`InspectionRunnerHandler`** — async target. Builds the `InvokeHarness` request from
`HarnessConfig` (server-owned, from environment), sends the question and chunk ids as one user
message, consumes the event stream into an `AgentTranscript`, and records the verdict.

```kotlin
data class AgentSession(
    val runtimeSessionId: String,   // "insp-" + 32 hex chars + "-" + UUID → > 33 chars (Req 10.3)
    val policySessionId: String,    // fresh per Inspection (Req 10.4)
)
```

Stream handling: `contentBlockStart`/`Delta` with `toolUse` and `toolResult` are recorded into the
transcript; `messageStop.stopReason` is recorded; `validationException`,
`internalServerException` and `runtimeClientError` events mark the Inspection `FAILED`. A stop reason
of `max_iterations_exceeded`, `max_output_tokens_exceeded` or `timeout_exceeded` is recorded as a
failure, so the verdict is `UNRESOLVED`, never `REPAIRED` (Req 10.8).

**Inline function `request_repair_approval` (Req 7.9).** Declared on the Harness. When the stream
ends with `stopReason = tool_use` for it, the runner records `AWAITING_APPROVAL` (Req 10.9) and returns a tool
result telling the agent approval is pending. It creates **no** approval record. The approval endpoint
itself is Feature 2.

**Kill switch (Req 10.6).** The runner checks the inherited `KillSwitchGate` before `InvokeHarness`;
when disabled it completes the Inspection as feature-unavailable with zero Harness calls.

### Harness configuration (Req 8, 14)

Declared in SAM; values below are the **intended configuration**, with CFN property names verified
against the `AWS::BedrockAgentCore::Harness` reference.

| Field | Value | Requirement |
|---|---|---|
| model | `bedrockModelConfig` with `modelId: !Ref AgentModelId`, `apiFormat: converse_stream`, explicit `maxTokens`, low `temperature` | 14.4, 14.5, 14.8 |
| systemPrompt | Loaded from `deployment/aws/sam/agent/system-prompt.md` | 14.6 |
| truncation | Explicit `summaryRatio` and `preserveRecentMessages` | 14.7 |
| tools | One `agentcore_gateway` entry + inline function `request_repair_approval` | 7.9, 8.2 |
| allowedTools | Exactly the five Gateway tool selectors + `request_repair_approval` | 8.2, 8.3 |
| maxIterations / maxTokens / timeoutSeconds | Explicit; `timeoutSeconds` below the runner Lambda timeout | 8.4 |
| memory | `disabled` | 8.20 |
| skills, remote MCP, browser, code interpreter | Absent | 8.21 |

The Feature 1 system prompt is a minimal placeholder that states the nine rules and the tool order;
Feature 2 writes the real investigation instructions. It is still declared explicitly so no
Service_Default instruction set is ever in effect.

### Policies (Req 6.7, 8.5, 8.6)

Policy statements are authored as `.cedar` files under `deployment/aws/sam/policies/` and embedded by
SAM. Baseline set for Feature 1:

- `permit` each of the five tools for the Execution_Role principal on this Gateway.
- `permit` `fetch_reference_chunk` only `when` `context.input.chunkId` matches the Chunk_Id format and
  `context.input.inspectionId` matches the Inspection_Id format.
- `forbid` `publish_repair_proposal` unconditionally in Feature 1 (Req 8.22). Feature 2 replaces this with the
  Dogwood temporal approval policy. Forbidding outright now means the protected tool is closed until
  the approval gate exists, rather than open by omission.

Default-deny covers everything else. The engine is attached with mode `ENFORCE`.

### IAM (Req 8.7–8.19)

| Role | May do | On |
|---|---|---|
| Execution_Role (Harness) | `bedrock:InvokeModel*` | selected Harness_Model + its inference profile ARNs |
| | `bedrock-agentcore:InvokeGateway` | the Gateway ARN |
| | trust: `bedrock-agentcore.amazonaws.com` with `aws:SourceAccount` + `aws:SourceArn` | — |
| Gateway_Role | `lambda:InvokeFunction` | the five Tool_Lambda ARNs |
| `validate_question_structure` role | logs only | its log group |
| `review_question` role | `bedrock:InvokeModel` | review model ARNs |
| `fetch_reference_chunk` role | `dynamodb:GetItem` | Inspection_Store table ARN |
| `revalidate_corrected_question` role | `bedrock:InvokeModel` | review model ARNs |
| `publish_repair_proposal` role | `dynamodb:GetItem`, `dynamodb:PutItem` | Inspection_Store table ARN |
| Inspection API role (Req 8.23) | `dynamodb:PutItem`, `BatchWriteItem`, `GetItem`; `lambda:InvokeFunction` | table; runner ARN |
| Orchestrator_Role (runner) | `bedrock-agentcore:InvokeHarness` (+ the runtime action the docs require) | Harness + endpoint ARNs |
| | `dynamodb:GetItem`, `PutItem`, `UpdateItem` | table |
| every role (Req 8.24) | `kms:Decrypt`/`GenerateDataKey` | the stack key, via `kms:ViaService` |

Every Tool_Lambda carries a resource policy allowing `lambda:InvokeFunction` only by
`bedrock-agentcore.amazonaws.com` with `aws:SourceAccount` and `aws:SourceArn` = the Gateway
(Req 8.17). `bedrock-agentcore:InvokeAgentRuntimeCommand` appears nowhere (Req 8.8).

### Observability (Req 15)

- Tracing enabled on the Harness and the Gateway, so spans land in the `aws/spans` log group.
- Every Lambda gets an explicitly declared log group with `RetentionInDays: !Ref LogRetentionDays`.
- One customer-managed KMS key for logs and the table; its policy allows the CloudWatch Logs service
  principal for this account and region, DynamoDB via service, and the account root.
- The feature records which signals are automatic (AgentCore invocation, latency, error and session
  metrics; policy decision metrics) and which are not (token usage), and what Evaluations needs from
  the spans.

### SnapStart priming (Req 11)

Every new handler follows the inherited `ReviewHandler` shape: Koin bootstrap and client creation in
the constructor, and `Core.getGlobalContext().register(Priming(::warmUp))` inside the handler's own
`init` block (Req 11.3). `warmUp` encodes a fixed, empty sample of the handler's response type — no
clock, no randomness, no caller data (Req 11.6).

The wiring test loads the handler class named in the SAM template (parsed from the template, not
hard-coded) with a CRaC context test double and asserts a resource was registered. It does not invoke
`beforeCheckpoint`; that is the separate behaviour test (Req 11.4, 11.5).

## Data Models

### Inspection request (`POST /v1/inspections`)

```jsonc
{
  "question":    { /* inherited QuestionUnderReview shape */ },
  "examContext": { /* inherited ExamContext shape, optional */ },
  "referenceChunks": [                       // optional, ≤ MAX_CHUNKS
    { "chunkId": "...", "text": "...", "source": { "title": "...", "locator": "...", "uri": "..." } }
  ]
}
```

### Inspection status (`GET /v1/inspections/{id}`)

```jsonc
{ "inspectionId": "...", "status": "ACCEPTED | RUNNING | AWAITING_APPROVAL | COMPLETED | FAILED",
  "report": { /* present only when COMPLETED */ } }
```

The full report shape — review, original, proposal, diff, unresolved findings — is fixed in
Feature 2. Feature 1 returns the verdict and findings the Decision_Core produces.

### Harness configuration value

```kotlin
data class HarnessConfig(
    val harnessArn: String, val endpointName: String,
    val maxIterations: Int, val maxTokens: Int, val timeoutSeconds: Int,
)   // read from environment only; no field is populated from a request
```

## Correctness Properties

Each property is implemented as a jqwik property test with at least 100 tries, following the
inherited suite.

### Property 1: Proposed question serialization round-trip

For all Proposed_Questions, `decode(encode(q)) == q`.

**Validates: Requirements 4.6**

### Property 2: A tool failure never yields REPAIRED

For all transcripts containing a `Failed` or `Denied` result, `FinalVerdictPolicy` never returns `REPAIRED`.

**Validates: Requirements 5.3**

### Property 3: Missing or incomplete revalidation is rejected

For all proposals whose revalidation is missing or incomplete, `RevalidationGate.admits` is false.

**Validates: Requirements 5.5**

### Property 4: Repair budget boundary

For all budgets, `permitsAnother ⇔ attemptsMade < maxAttempts`; with `maxAttempts = 0`, never.

**Validates: Requirements 5.7**

### Property 5: Citations survive only if retrieved

For all proposals and ledgers, every citation surviving `filter` is in the ledger, and every removed one produced a Finding.

**Validates: Requirements 5.9, 5.10**

### Property 6: Harness overrides never reach the Harness

For all requests with arbitrary Harness_Override fields, the `AgentRequest` equals the one built from the same request without them.

**Validates: Requirements 10.2**

### Property 7: Logs are content-free

For all generated content, no Tool_Lambda or Orchestrator log line contains it.

**Validates: Requirements 7.10, 10.7**

### Property 8: Malformed tool arguments never reach the delegate

For all malformed tool arguments, the handler returns a failed Tool_Result and the delegate is never called.

**Validates: Requirements 7.4**

### Property 9: Delegate exceptions never leak

For all exceptions thrown by a delegate, the Tool_Result reason is fixed and contains no exception text.

**Validates: Requirements 7.5**

### Property 10: Session identifiers are long and unique

`runtimeSessionId` length ≥ 33 and both session ids are distinct across generated Inspections.

**Validates: Requirements 10.3, 10.4**

`FinalVerdictPolicy` additionally gets an **exhaustive** example test over the full combination of
structural result × review result × tool failure × approval state, because that space is small and
finite (Requirement 12.3).

## Error Handling

| Situation | Behaviour |
|---|---|
| Invalid inspection request | `400`, uniform `{"error": ...}`, nothing persisted, runner not invoked (Req 9.8) |
| Unknown Inspection_Id on `GET` | `404`, uniform error shape |
| Unexpected fault in the API handler | `500`, fixed generic message, exception type logged only |
| Runner fails before or during `InvokeHarness` | Inspection marked `FAILED` with a fixed reason; no Lambda retry |
| Harness stream error event | Inspection `FAILED` |
| Harness limit stop reason | Recorded as failure; verdict `UNRESOLVED` |
| Tool argument decode failure | Failed Tool_Result, delegate not called |
| Tool delegate exception | Failed Tool_Result, fixed reason, no exception text |
| Kill switch off | Inspection completes as feature-unavailable, zero Harness calls |

## Testing Strategy

All of Feature 1 is local and free (Req 12.8). No test calls a model or AWS.

| Kind | What | Requirement |
|---|---|---|
| Path tests | Each Decision_Core component; exhaustive `FinalVerdictPolicy`; budget boundaries | 12.1–12.3 |
| Property tests | P1–P10 | see table above |
| Configuration-contract tests | Parse `template.yaml` with the existing snakeyaml test dependency; assert Req 8.2–8.20 and 15.1, including no Forbidden_Tool_Selector, no Wildcard_Grant, no Command_Execution_Action | 12.4 |
| Tool-schema contract test | Regenerate each schema from its serial descriptor; compare with the committed file | 7.8 |
| Architecture tests | No AWS SDK / model client in `domain`, `application`, `agent:domain`, `agent:application`; no Agent_Framework on any resolved classpath; no inherited module depends on an Agent_Module | 12.5, 12.6, 17.3 |
| Separability check | Build with the Agent_Modules excluded via a Gradle property | 17.4, 17.5 |
| Priming wiring tests | One per handler named in the template | 11.4 |
| Inherited suite | Runs unchanged after the rename | 3.4 |
| Lint | `sam validate --lint` exits 0 | 8.21 |

`testLocal` is a registered Gradle `Test` task aggregating path, property, contract, architecture and
wiring tests across modules (Req 12.7). `./gradlew build` remains the blocking gate including Kover
(Req 12.9, 12.10).

## Open items carried into tasks

1. **Gateway Lambda target event shape** — read the Gateway Lambda-target documentation before writing
   `ToolHandler.decode`.
2. **CFN property names** for each AgentCore resource — read the CFN reference per resource before
   writing it.
3. **Inspection binding at the Gateway** (Req 13.1) — determines whether Req 6.8 or 6.9 applies. If
   neither a Gateway binding nor a policy-visible binding exists, that is reported back rather than
   worked around, since Req 6.9 would then be unimplementable as written.
4. **Offline Cedar/Dogwood evaluation** (Req 13.3) — if available, policy decision tests join
   `testLocal`.
5. **Harness_Model selection** (Req 14, D4) — needed before the Execution_Role's model ARNs can be
   written.
