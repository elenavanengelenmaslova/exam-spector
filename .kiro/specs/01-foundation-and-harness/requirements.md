# Requirements Document

## Introduction

This is Feature 1 of four (see `docs/delivery-plan.md`). It moves ExamSpector from its **current
state** to the **foundation of the target architecture** in `docs/architecture.md`.

### Current state (verified)

The repository is a copy of an earlier review service's Stage-1 code. It contains **no agent framework**:
no Koog, no Dokimos, no Strands, no agent loop of any kind. The review engine calls Amazon Bedrock
directly through the Converse API (`BedrockReviewAdapter`), behind the `AiReviewPort`. Its runtime
dependencies are the AWS SDK for Kotlin (`bedrockruntime`), Koin, CRaC, kotlinx serialization and
coroutines; tests use JUnit 6, jqwik and mockk. Koog and Dokimos appeared only in the copied steering
and specs, and have been removed from both.

So the migration is **not** a framework swap. It is the construction of an agent layer — on the
Amazon Bedrock AgentCore Managed Harness — on top of a review engine that is kept as-is and becomes
the agent's first tool.

### Target of this feature

Feature 1 builds the container the agent runs inside, and the guarantees that container enforces. It
deliberately adds **no agent behaviour**: investigation, repair and the live gates are Feature 2.

1. **Identity and attribution** — an independently identifiable ExamSpector that cannot collide with
   the earlier review service's deployed stack, with Apache 2.0 and the derivation retained.
2. **The deterministic decision core** — the repair model and the pure-Kotlin components that compute
   mandatory outcomes from tool results rather than from the agent's prose.
3. **The tool surface** — five Kotlin tool Lambdas behind an AgentCore Gateway.
4. **The agent boundary as infrastructure** — Gateway, policy engine, harness and execution role
   declared in SAM.
5. **The orchestrator** — the only component that invokes the harness.
6. **Local proof** — path tests and configuration-contract tests, at zero cost.

### Assumed decisions

These open decisions from `docs/delivery-plan.md` are taken at their **proposed defaults** so this
feature is not blocked. Each is marked where it is used; overriding one changes only the criteria
that cite it.

| Decision | Assumed default |
|---|---|
| D1 — naming | Root project `exam-spector`; base package `nl.vintik.examspector`; SAM stack `exam-spector`; function and log-group prefix `examspector-`; artifact names prefixed `examspector-`. |
| D2 — persistence | One DynamoDB table, `examspector-inspections`, keyed by inspection identifier, KMS-encrypted, with a TTL. |
| D3 — approver | Approval is created only by a separate IAM-authenticated call, by a principal that is not the harness execution role. |
| D4 — models | **Open.** Requirement 14 requires the choice to be made and recorded; it does not presume an answer. |
| D11 — async inspection API | **Pending your confirmation.** Requirement 9 changes the inspection contract to `202` + `GET` to avoid the API Gateway integration timeout (Correction B). |

### Two design corrections this feature must carry

Verifying the target design against the current AgentCore and API Gateway documentation surfaced
two problems in the earlier design documents. They are requirements here, not footnotes.

**Correction A — a static policy cannot know a per-inspection scope.** `docs/architecture.md` and
`docs/agent-policies.md` say a Cedar policy permits `fetch_reference_chunk` only for chunk ids in
*this inspection's* set. A Cedar or Dogwood policy is static: it sees the principal, the action, the
gateway and the tool-call input, and has no access to a per-request set held by the application.
**Per-inspection scope is therefore enforced by the tool and the store, not by policy.** Policy
still enforces what is static: which tools exist, which are protected, and the shape of their
arguments. Requirement 6 defines the scope mechanism and Requirement 13 requires the two documents
to be corrected.

**Correction B — an agent run may outlast the API Gateway integration timeout.** The API Gateway
integration timeout defaults to 29 seconds. It can be raised for Regional REST APIs through a
service-quota increase, which can require reducing the account-level throttle quota. An agent run
makes several model calls and several tool calls, and the inherited review alone is up to seven
parallel model calls. Requirement 9 makes the inspection endpoint independent of that timeout.

### Reuse of the existing model

`QuestionUnderReview`, `QuestionOption`, `QuestionFormat`, `ExamContext`, `DifficultyLevel`,
`DepthOfKnowledge`, `ReviewReport`, `Assessment`, `ReviewDimension`, `Verdict`, `EvidenceBasis`,
`Suggestion`, `AiReviewPort`, `ReviewQuestionUseCase`, `ReviewOutcome`, `QuestionStructure`,
`StructuralValidation`, `StructuralViolation`, `ApplicableDimensions`, `BedrockReviewAdapter`,
`PromptBuilderService`, `OutputSchemaValidator`, the prompt files, `Environment`, `KillSwitchGate`,
`ReviewTuning`, and the `/v1/reviews` edge are consumed **as-is**. This feature renames their package
and does not change their behaviour.

### Out of scope

Agent behaviour, the harness system prompt and instructions, the guardrail, and the repair flow
(Feature 2); the evaluation suite (Feature 3); deployment and the article (Feature 4); SSE response
streaming (deferred, `99-deferred-response-streaming-sse`).

**Nothing in this feature deploys, calls a model, or calls AWS.** Every criterion is verifiable by
`./gradlew build` and `sam validate --lint`, except the investigations in Requirement 13, which read
documentation.

## Glossary

- **ExamSpector**: This application.
- **Earlier review service**: The application ExamSpector was copied from, whose deployed stack must not be
  affected.
- **Inherited_Component**: Any source file, test, prompt, or configuration present in the initial
  copy from the earlier review service.
- **New_Component**: Any source file, test, prompt, or configuration added for ExamSpector.
- **Review_Engine**: The inherited review pipeline behind `ReviewQuestionUseCase` and `AiReviewPort`.
- **Structural_Validator**: The inherited `QuestionStructure` validator.
- **Inspection**: One agent run over one submitted question, identified by an Inspection_Id.
- **Inspection_Id**: A server-generated identifier for one Inspection, containing at least 128 bits
  of cryptographically secure randomness.
- **Reference_Chunk**: One caller-supplied unit of reference material: a Chunk_Id, the chunk text,
  and optional source metadata.
- **Chunk_Id**: A caller-supplied identifier for a Reference_Chunk, unique within one Inspection.
- **Inspection_Scope**: The set of Chunk_Ids supplied with one Inspection. It is the complete set of
  reference material that Inspection may read.
- **Inspection_Store**: The DynamoDB table holding Inspection records, their Reference_Chunks, repair
  proposals and approval records (D2).
- **Proposed_Question**: A complete corrected question — stem, options, answer key, explanations and
  format — never a partial patch.
- **Repair_Proposal**: A Proposed_Question together with its change list, evidence citations and
  revalidation result.
- **Question_Diff**: The explicit list of differences between the original question and a
  Proposed_Question.
- **Finding**: One recorded problem with a question, with the dimension it concerns and the reason it
  is or is not resolved.
- **Repair_Verdict**: The final outcome of an Inspection: `REPAIRED`, `UNRESOLVED`, or `REVIEW_ONLY`.
- **Decision_Core**: The pure-Kotlin components in `software:agent:application` that compute mandatory
  outcomes: Review_Scope, Repair_Budget, Repair_Decision, Evidence_Ledger, Revalidation_Gate,
  Approval_Gate, Finding_Ledger and Final_Verdict_Policy.
  - **Review_Scope**: Decides whether a Chunk_Id belongs to an Inspection_Scope.
  - **Repair_Budget**: Decides whether another correction attempt is permitted.
  - **Repair_Decision**: Decides, from a review result, whether repair is needed and for which
    dimensions.
  - **Evidence_Ledger**: Records the Chunk_Ids actually retrieved and filters citations against them.
  - **Revalidation_Gate**: Decides whether a Repair_Proposal has been revalidated.
  - **Approval_Gate**: Decides whether a Protected_Tool call has a matching approval record.
  - **Finding_Ledger**: Collects the Findings raised during an Inspection.
  - **Final_Verdict_Policy**: Computes the Repair_Verdict from the Tool_Results.
- **Tool_Result**: The structured result a Tool_Lambda returns, including whether the call succeeded.
- **Tool_Lambda**: One of the five AWS Lambda functions exposed to the agent through the Gateway.
- **Protected_Tool**: A Tool_Lambda whose call changes external state. In this feature the only
  Protected_Tool is `publish_repair_proposal`.
- **Gateway**: The AgentCore Gateway (`AWS::BedrockAgentCore::Gateway`) exposing the Tool_Lambdas to
  the Harness as MCP tools.
- **Policy_Engine**: The AgentCore policy engine (`AWS::BedrockAgentCore::PolicyEngine`) attached to
  the Gateway.
- **Harness**: The AgentCore Managed Harness (`AWS::BedrockAgentCore::Harness`).
- **Execution_Role**: The IAM role the Harness assumes.
- **Orchestrator**: The agent-layer Lambda functions that accept, run and report Inspections: an
  API function that accepts and reads Inspections, and a runner function that executes them. The
  runner function is the only component that invokes the Harness, and its role is the
  Orchestrator_Role.
- **Allowed_Tools**: The Harness `allowedTools` configuration.
- **Harness_Override**: Any `InvokeHarness` field that overrides Harness configuration for one
  invocation: `model`, `systemPrompt`, `tools`, `allowedTools`, `skills`, `maxIterations`,
  `maxTokens`, `timeoutSeconds`, and `actorId`.
- **Forbidden_Tool_Selector**: Any of `*`, `@builtin`, `shell`, `read`, `write`, `edit`,
  `file_operations`, any selector matching `file_*`, `subagent`, `web_fetch`, `todo_write`, and
  `retrieve_context`.
- **Wildcard_Grant**: An IAM statement whose `Action` is `*` or ends in `:*`, or whose `Resource` is
  `*`.
- **Command_Execution_Action**: The IAM action `bedrock-agentcore:InvokeAgentRuntimeCommand`, which
  runs a shell command in a harness session without passing through the model or Allowed_Tools.
- **Path_Test**: A local unit or property test of one Decision_Core component, with no model call and
  no AWS call.
- **Configuration_Contract_Test**: A local test that parses the SAM template or harness configuration
  and asserts a property of the declared agent boundary.
- **Priming_Resource**: A CRaC `org.crac.Resource` that warms initialisation before a SnapStart
  snapshot.
- **Tool_Role**: The IAM execution role of one Tool_Lambda. Each Tool_Lambda has its own.
- **Gateway_Role**: The IAM role the Gateway assumes to invoke the Tool_Lambdas.
- **Orchestrator_Role**: The IAM execution role of the Orchestrator.
- **Harness_Model**: The model the Harness uses, declared in its `bedrockModelConfig`.
- **Service_Default**: A Harness setting that AgentCore supplies when the field is omitted —
  currently the model, the system prompt, and the context-truncation policy. Service_Defaults can
  change without notice.
- **Agent_Framework**: Any agent-orchestration library, including Koog, Strands Agents, LangGraph,
  LangChain, CrewAI and Spring AI agents.
- **Agent_Module**: A Gradle module added for ExamSpector's agent layer, under `software:agent:*` or
  `software:infra:aws:agent*`, as opposed to an Inherited_Component module. Agent_Modules may depend
  on Inherited_Component modules; the reverse is forbidden.

## Requirements

### Requirement 1: Establish an independent ExamSpector identity

**User Story:** As the maintainer, I want ExamSpector to be independently identifiable, so that it
can be published as original work and deployed without touching the earlier review service's stack.

#### Acceptance Criteria

1. THE build SHALL declare the root project name `exam-spector` (D1).
2. THE build SHALL place every Kotlin source and test under the base package `nl.vintik.examspector`
   (D1).
3. WHEN the rename is complete, THE repository SHALL contain no Kotlin package declaration or import
   beginning with the earlier service's package name.
4. THE SAM configuration SHALL declare the stack name `exam-spector` (D1).
5. THE SAM template SHALL give every function, log group, table, API and role it names explicitly a
   physical name beginning with `examspector-` (D1).
6. THE SAM template SHALL contain no physical resource name beginning with the earlier service's resource prefix.
7. THE build SHALL name every deployable artifact with the prefix `examspector-` (D1).
8. WHEN `deploy.sh` runs, THE script SHALL target the `exam-spector` stack and no other stack.

### Requirement 2: Retain licensing and attribution

**User Story:** As the maintainer, I want the licence and the derivation recorded precisely, so that
reuse is attributed and the originality claim is exact.

#### Acceptance Criteria

1. THE repository SHALL retain the Apache License 2.0 `LICENSE` file with its content unchanged.
2. THE repository SHALL contain a `NOTICE` file stating that ExamSpector is derived from an earlier review service by the same author
   and naming the earlier review service's repository.
3. THE `README.md` SHALL describe ExamSpector, its one defined job, and its derivation from
   the earlier review service.
4. THE repository SHALL contain a provenance table listing every Gradle module by name with a short
   descriptive note for each.
5. THE `README.md` and the provenance table SHALL NOT describe any Inherited_Component as new
   ExamSpector agent functionality.

### Requirement 3: Preserve the inherited review behaviour

**User Story:** As a consumer of the review API, I want `/v1/reviews` to behave exactly as before, so
that the agent layer can later move into the earlier review service as additive modules rather than a fork.

#### Acceptance Criteria

1. THE `POST /v1/reviews` endpoint SHALL accept the same request schema and return the same response
   schema as before the rename.
2. THE `POST /v1/reviews` endpoint SHALL return the same HTTP status codes and the same
   `{"error": "<message>"}` error shape for the same inputs as before the rename.
3. THE `docs/api/openapi.yaml` definition of `POST /v1/reviews` SHALL be unchanged apart from
   identifier renames.
4. WHEN the rename is complete, THE full inherited test suite SHALL pass with changes limited to
   package declarations, imports and renamed identifiers.
5. THE rename SHALL NOT change the behaviour of any Inherited_Component.
6. THE `software:infra:aws:api` module SHALL declare no datastore dependency, so that the inherited
   no-persistence architecture test continues to guarantee that the `/v1/reviews` path is stateless.
7. THE Inspection_Store client SHALL be declared only in Agent_Modules.

### Requirement 4: Add the repair domain model

**User Story:** As the agent's caller, I want a proposed correction expressed as a domain type, so
that a repair is structurally checkable rather than free text.

#### Acceptance Criteria

1. THE `software:agent:domain` module SHALL define Proposed_Question, Repair_Proposal, Question_Diff,
   Finding, Repair_Verdict and an evidence-citation type.
2. THE Proposed_Question type SHALL require a stem, at least two options, a question format, and an
   explanation per option, so that a partial patch cannot be represented.
3. THE Repair_Verdict type SHALL have exactly the values `REPAIRED`, `UNRESOLVED` and `REVIEW_ONLY`.
4. THE evidence-citation type SHALL carry a Chunk_Id and the claim it supports.
5. THE `software:agent:domain` module SHALL depend only on the Kotlin standard library,
   `kotlinx-serialization-json`, and `software:domain`.
6. FOR ALL Proposed_Questions, serialising to JSON and deserialising SHALL produce an equal value.

### Requirement 5: Add the deterministic Decision_Core

**User Story:** As a security reviewer, I want every mandatory outcome computed by application code
from tool results, so that a manipulated agent cannot change an outcome.

#### Acceptance Criteria

1. THE Decision_Core SHALL be implemented in `software:agent:application`, with no dependency on any
   AWS SDK, any model client, or any Agent_Framework.
2. THE Final_Verdict_Policy SHALL compute the Repair_Verdict solely from Tool_Results and SHALL NOT
   accept a verdict, evidence claim or approval claim from the agent as an input.
3. IF any Tool_Result in an Inspection records a failure or a policy denial, THEN THE
   Final_Verdict_Policy SHALL NOT return `REPAIRED`.
4. IF the most recent structural validation of the Proposed_Question reports any violation, THEN THE
   Final_Verdict_Policy SHALL return `UNRESOLVED`.
5. IF a Repair_Proposal has no revalidation result, or its revalidation result is incomplete, THEN
   THE Revalidation_Gate SHALL reject it and THE Final_Verdict_Policy SHALL NOT return `REPAIRED`.
6. WHEN the Review_Engine reports no assessment requiring repair, THE Repair_Decision SHALL select the
   review-only path and THE Final_Verdict_Policy SHALL return `REVIEW_ONLY`.
7. THE Repair_Budget SHALL permit a correction attempt only while the attempts made are fewer than the
   configured maximum, and SHALL permit none when the configured maximum is zero.
8. WHEN the Repair_Budget is exhausted without a passing revalidation, THE Final_Verdict_Policy SHALL
   return `UNRESOLVED` together with every unresolved Finding.
9. THE Evidence_Ledger SHALL record only Chunk_Ids returned by successful `fetch_reference_chunk`
   Tool_Results.
10. IF a Repair_Proposal cites a Chunk_Id absent from the Evidence_Ledger, THEN THE Evidence_Ledger
    SHALL remove that citation from the Repair_Proposal and THE Finding_Ledger SHALL record a Finding
    stating that the citation was unsupported.
11. IF a judgment is not supported by any Chunk_Id in the Evidence_Ledger, THEN THE Evidence_Ledger
    SHALL NOT label that judgment `SUPPLIED_GUIDELINES`.
12. THE Approval_Gate SHALL permit a Protected_Tool call only when an approval record exists for the
    same Repair_Proposal identifier.
13. THE Review_Scope SHALL report a Chunk_Id as in scope only when it belongs to the Inspection_Scope
    of the same Inspection.

### Requirement 6: Enforce the Inspection_Scope through a channel the agent cannot forge

**User Story:** As a security reviewer, I want reference access bound to the inspection it belongs to,
so that an agent told to read another inspection's documents cannot.

#### Acceptance Criteria

1. WHEN an Inspection is created, THE Orchestrator SHALL generate its Inspection_Id with at least 128
   bits of cryptographically secure randomness.
2. WHEN an Inspection is created, THE Orchestrator SHALL write the Inspection_Scope and its
   Reference_Chunks to the Inspection_Store under that Inspection_Id before invoking the Harness.
3. WHEN `fetch_reference_chunk` is called, THE Tool_Lambda SHALL read the Reference_Chunk only by the
   composite key of Inspection_Id and Chunk_Id.
4. IF the requested Chunk_Id is not in the Inspection_Scope stored for that Inspection_Id, THEN THE
   Tool_Lambda SHALL return a failed Tool_Result with a fixed, content-free reason and no chunk text.
5. THE `fetch_reference_chunk` Tool_Lambda's IAM role SHALL be limited to `dynamodb:GetItem` on the
   Inspection_Store table ARN.
6. THE Orchestrator SHALL NOT include an Inspection_Id other than the current one in any input it
   passes to the Harness.
7. THE Policy_Engine SHALL enforce the static constraints of each tool call — the tool name and the
   format of its arguments — and, except as provided in criterion 9, THE system SHALL NOT rely on a
   policy to decide per-inspection scope membership.
8. WHERE the investigation in Requirement 13 finds that the Gateway can bind a tool call to its
   Inspection through a value the agent cannot supply, THE Tool_Lambdas SHALL use that binding in
   preference to an agent-supplied Inspection_Id.
9. IF the investigation in Requirement 13 finds that the Gateway cannot bind a tool call to its
   Inspection, THEN THE Policy_Engine SHALL be extended to enforce the Inspection binding of each tool
   call, without changes to the Gateway configuration.
10. WHERE criterion 9 applies, THE feature SHALL record in `docs/architecture.md` the policy input
    that carries the Inspection binding and the evidence that the agent cannot supply or alter it.
11. THE store-keyed scope checks in criteria 3 to 5 SHALL remain in force whichever binding mechanism
    applies.
12. THE SAM template SHALL declare the Inspection_Store encrypted with the stack's customer-managed
   KMS key, with a TTL attribute and on-demand billing.
13. WHEN the Orchestrator writes an item for an Inspection, THE Orchestrator SHALL set that item's
   expiry no later than the configured retention period after the Inspection was created.
14. THE Inspection_Store SHALL be the only datastore this feature creates.
15. THE `fetch_reference_chunk` Tool_Lambda SHALL return the same failed Tool_Result for a Chunk_Id
   that does not exist as for a Chunk_Id outside the Inspection_Scope, so that the response does not
   reveal whether a chunk exists.

### Requirement 7: Expose a minimal tool surface

**User Story:** As a security reviewer, I want the agent to reach exactly the tools it needs, so that
there is no unauthorized capability to misuse.

#### Acceptance Criteria

1. THE system SHALL provide exactly five Tool_Lambdas: `review_question`,
   `validate_question_structure`, `fetch_reference_chunk`, `revalidate_corrected_question` and
   `publish_repair_proposal`.
2. THE `validate_question_structure` Tool_Lambda SHALL delegate to the Structural_Validator without
   changing its behaviour.
3. THE `review_question` Tool_Lambda SHALL delegate to `ReviewQuestionUseCase` without changing its
   behaviour.
4. WHEN a Tool_Lambda receives arguments that fail its input schema, THE Tool_Lambda SHALL return a
   structured failed Tool_Result to the caller, SHALL NOT propagate a raw exception, SHALL NOT ignore
   the error, and SHALL NOT perform the tool's operation.
5. IF a Tool_Lambda encounters an internal error, THEN THE Tool_Lambda SHALL return a failed
   Tool_Result with a fixed, content-free reason and SHALL NOT return exception text.
6. WHEN `publish_repair_proposal` is called, THE Tool_Lambda SHALL verify the approval record through
   the Approval_Gate before writing anything, and SHALL return a failed Tool_Result without writing
   when the check fails.
7. THE repository SHALL define an MCP tool schema for each Tool_Lambda.
8. FOR EACH Tool_Lambda, THE field names, field types and required fields of its MCP tool schema SHALL
   equal those of its Kotlin input type.
9. THE system SHALL declare the inline function `request_repair_approval`, and THE Orchestrator SHALL
   handle its handoff without creating an approval record.
10. EACH Tool_Lambda SHALL log only identifiers, tool names, Tool_Result status values and metrics,
    and SHALL NOT log question content, option text, explanations, exam context or Reference_Chunk
    text.
11. THE inherited content-free logging property test SHALL be extended to cover every Tool_Lambda.

### Requirement 8: Enforce the agent boundary in infrastructure

**User Story:** As a security reviewer, I want the agent's limits declared in infrastructure rather
than requested in a prompt, so that they hold whatever the model decides.

#### Acceptance Criteria

1. THE SAM template SHALL declare the Gateway, one `GatewayTarget` per Tool_Lambda, the
   Policy_Engine, the Harness, and a `HarnessEndpoint`.
2. THE Harness SHALL declare Allowed_Tools as an explicit list naming only the five Gateway tools and
   `request_repair_approval`.
3. THE Allowed_Tools SHALL contain no Forbidden_Tool_Selector.
4. THE Harness SHALL declare explicit values for `maxIterations`, `maxTokens` and `timeoutSeconds`.
5. THE Gateway SHALL attach the Policy_Engine with enforcement mode `ENFORCE`.
6. THE Policy_Engine SHALL hold at least one policy naming each Protected_Tool.
7. THE Execution_Role trust policy SHALL allow only `bedrock-agentcore.amazonaws.com` to assume it, and
   only with an `aws:SourceAccount` condition and an `aws:SourceArn` condition scoped to this
   account's harnesses.
8. THE SAM template SHALL grant the Command_Execution_Action to no principal.
9. THE SAM template SHALL contain no Wildcard_Grant.
10. THE Execution_Role SHALL be granted Bedrock model invocation only on the model and inference
    profile ARNs of the Harness_Model selected under Requirement 14.
11. EACH Tool_Lambda SHALL have its own Tool_Role, granting only the actions and resources that tool
    uses.
12. THE Tool_Roles of `review_question` and `revalidate_corrected_question` SHALL be the only
    Tool_Roles granted Bedrock model invocation, and only on the review model's ARNs.
13. THE Tool_Roles of `validate_question_structure` and `review_question` SHALL be granted no access to
    the Inspection_Store.
14. THE Tool_Role of `publish_repair_proposal` SHALL be limited to reading the approval record and
    writing the Repair_Proposal for the Inspection_Store table ARN, and SHALL be the only Tool_Role
    granted a write action.
15. THE Gateway_Role SHALL be granted `lambda:InvokeFunction` only on the ARNs of the five
    Tool_Lambdas.
16. EACH Tool_Lambda resource policy SHALL allow invocation only by the Gateway, with
    `aws:SourceAccount` and `aws:SourceArn` conditions.
17. THE Orchestrator_Role SHALL be the only role granted `bedrock-agentcore:InvokeHarness`, and only on
    the Harness and its endpoint ARNs.
18. THE Execution_Role SHALL be granted `bedrock-agentcore:InvokeGateway` only on the Gateway ARN.
19. THE Harness SHALL declare its memory configuration as `disabled`, so that no Inspection content
    carries across sessions.
20. THE Harness SHALL declare no `skills`, no `remote_mcp` tool, no browser tool and no code
    interpreter tool.
21. WHEN the SAM template changes, `sam validate --lint` run from `deployment/aws/sam/` SHALL exit with
    status 0.
22. WHILE the approval mechanism of Feature 2 is not in place, THE Policy_Engine SHALL forbid every
   call to `publish_repair_proposal`.
23. THE inspection API function's role SHALL be limited to writing and reading Inspection_Store
   items and to invoking the runner function.
24. EACH role SHALL be granted use of the stack's KMS key only through `kms:ViaService` for the
   service that role uses.

### Requirement 9: Decouple the inspection endpoint from the integration timeout

**User Story:** As an integrator, I want a long agent run to complete reliably, so that I never
receive a gateway timeout for work that is still running.

#### Acceptance Criteria

1. WHEN a valid `POST /v1/inspections` request is received, THE Orchestrator SHALL persist the
   Inspection and return HTTP 202 with its Inspection_Id without waiting for the agent run to finish.
2. THE system SHALL run the agent for an accepted Inspection asynchronously, outside the request that
   created it.
3. WHEN `GET /v1/inspections/{inspectionId}` is called for an unfinished Inspection, THE API SHALL
   return its status without the report.
4. WHEN `GET /v1/inspections/{inspectionId}` is called for a finished Inspection, THE API SHALL return
   its status and report.
5. IF `GET /v1/inspections/{inspectionId}` names an Inspection_Id that does not exist, THEN THE API
   SHALL return HTTP 404 with the uniform error shape.
6. THE system SHALL NOT require raising the account's API Gateway integration timeout quota.
7. THE inspection endpoints SHALL use `AWS_IAM` authorization and the stage throttling settings.
8. IF a `POST /v1/inspections` request fails validation, THEN THE Orchestrator SHALL return HTTP 400
   with the uniform error shape, SHALL NOT persist anything, and SHALL NOT invoke the runner.
9. THE inspection API function SHALL invoke the runner function asynchronously with Lambda automatic
   retries disabled.
10. IF the runner function fails, THEN THE Orchestrator SHALL record the Inspection as `FAILED` with a
   fixed, content-free reason and SHALL NOT re-run the Inspection automatically.
11. THE Inspection status SHALL be one of `ACCEPTED`, `RUNNING`, `AWAITING_APPROVAL`, `COMPLETED` and
   `FAILED`.

### Requirement 10: Sanitize all Harness invocation input

**User Story:** As a security reviewer, I want the server to own every AI parameter, so that a caller
cannot redirect the agent.

#### Acceptance Criteria

1. THE Orchestrator SHALL build every `InvokeHarness` request from server-owned configuration.
2. IF an inspection request contains a field naming any Harness_Override, THEN THE Orchestrator SHALL
   strip that field, SHALL NOT forward its value to the Harness, and SHALL proceed with the Inspection
   using server-owned configuration.
3. THE Orchestrator SHALL generate a new `runtimeSessionId` of at least 33 characters for each
   Inspection.
4. THE Orchestrator SHALL generate a new policy session identifier for each Inspection.
5. THE Orchestrator SHALL pass question content and Reference_Chunk text to the agent only as
   structured message content or Tool_Results, and SHALL NOT insert it into the system prompt.
6. WHEN AI review is disabled by the inherited kill switch, THE Orchestrator SHALL complete the
   Inspection with a clearly marked feature-unavailable result and SHALL NOT invoke the Harness.
7. THE Orchestrator SHALL log only identifiers, verdicts, status values and metrics, and SHALL NOT log
   question content, option text, explanations, exam context or Reference_Chunk text.
8. IF the Harness response stream ends with a stop reason indicating an iteration, output-token or
   time limit, or contains an error event, THEN THE Orchestrator SHALL record the run as failed and
   THE Final_Verdict_Policy SHALL NOT return `REPAIRED`.
9. WHEN the Harness hands off a `request_repair_approval` call, THE Orchestrator SHALL record the
   Inspection as `AWAITING_APPROVAL`.

### Requirement 11: Preserve SnapStart priming

**User Story:** As an operator, I want cold starts to stay fast, so that the agent layer does not
regress the inherited latency profile.

#### Acceptance Criteria

1. THE Orchestrator and every Tool_Lambda SHALL run on `java25`, `arm64`, with SnapStart applied to
   published versions.
2. EACH handler SHALL perform its dependency-injection and client initialisation in its constructor.
3. EACH handler SHALL register a Priming_Resource from its own initialisation, so that registration
   does not depend on a separate construction of the Priming_Resource.
4. FOR EACH handler named in the SAM template, a wiring test SHALL assert that loading the handler
   class registers its Priming_Resource.
5. THE wiring test SHALL be separate from any test of the Priming_Resource's warm-up behaviour.
6. THE Priming_Resource SHALL NOT capture credentials, clock readings, random values, or caller
   content.

### Requirement 12: Prove the boundary with local tests

**User Story:** As a developer, I want the boundary verified on every build at zero cost, so that a
regression is caught before any money is spent.

#### Acceptance Criteria

1. THE build SHALL include Path_Tests for every Decision_Core component.
2. THE Repair_Budget Path_Tests SHALL cover the last permitted attempt, the first refused attempt, and
   a configured maximum of zero.
3. THE Final_Verdict_Policy Path_Tests SHALL cover every combination of structural result, review
   result, Tool_Result failure and approval state.
4. THE build SHALL include Configuration_Contract_Tests asserting Requirement 8 criteria 2 through 20
   and Requirement 15 criterion 1 against the SAM template as written.
5. THE build SHALL include an architecture test asserting that `software:domain`,
   `software:application`, `software:agent:domain` and `software:agent:application` depend on no AWS
   SDK and no model client.
6. THE build SHALL include a test asserting that no module's resolved runtime or test classpath
   contains an Agent_Framework.
7. THE build SHALL provide a `testLocal` Gradle task running every Path_Test and
   Configuration_Contract_Test.
8. THE Path_Tests and Configuration_Contract_Tests SHALL make no network call.
9. WHEN `./gradlew build` runs, THE build SHALL pass, including the inherited Kover coverage gate.
10. IF `./gradlew build` fails or the Kover coverage gate does not pass, THEN THE failure SHALL be
    treated as a violation of this requirement with no exemption, and THE change SHALL NOT be merged or
    released until the build passes.

### Requirement 13: Investigate the open questions and correct the design documents

**User Story:** As a developer, I want the unknowns resolved and the documents corrected, so that no
document claims a capability that does not exist.

#### Acceptance Criteria

1. THE feature SHALL determine, from current AWS documentation or a recorded experiment, whether the
   Gateway can bind a tool call to an Inspection through a value the agent cannot supply.
2. THE feature SHALL determine whether harness lifecycle hooks provide an enforcement point for tool
   calls, and record the answer.
3. THE feature SHALL determine whether Cedar and Dogwood policy decisions can be evaluated offline from
   the JVM (D7), and record the answer.
4. THE feature SHALL record each answer in `docs/testing.md` or `docs/architecture.md`, including a
   negative answer.
5. THE feature SHALL correct `docs/architecture.md` §5 and `docs/agent-policies.md` so that
   per-inspection scope membership is attributed to the Tool_Lambda and Inspection_Store rather than
   to a policy (Correction A).
6. THE feature SHALL correct `docs/architecture.md` §6 to describe the asynchronous inspection API
   (Correction B).
7. THE documents SHALL NOT describe any capability as available until it has been verified.

### Requirement 14: Select, pin and record the models and region

**User Story:** As the maintainer, I want the agent's model chosen deliberately and fixed, so that its
behaviour, cost and access permissions do not shift when AWS changes a default.

#### Acceptance Criteria

1. THE feature SHALL record in `docs/architecture.md` the deployment region and the evidence that every
   AgentCore capability this feature uses is available there.
2. THE feature SHALL record which model providers and API formats the Harness supports, as stated by the
   current AgentCore documentation, with the date the documentation was read.
3. THE feature SHALL confirm, through `aws bedrock list-inference-profiles` or `aws bedrock
   list-foundation-models` in the deployment region, that the selected Harness_Model is available
   there, and record the result.
4. THE Harness SHALL declare its Harness_Model explicitly in `bedrockModelConfig`, and SHALL NOT rely
   on the Service_Default model.
5. THE Harness SHALL declare the `converse_stream` API format explicitly.
6. THE Harness SHALL declare an explicit system prompt, and SHALL NOT rely on the Service_Default
   instructions.
7. THE Harness SHALL declare an explicit context-truncation policy, and SHALL NOT rely on the
   Service_Default truncation.
8. THE Harness_Model SHALL be supplied to the SAM template as a parameter whose default is the selected
   model, so that a model change is a reviewed configuration change.
9. THE feature SHALL record the selected Harness_Model, the inherited review model, and the reason for
   each choice, closing decision D4 for the agent model.
10. THE feature SHALL NOT select a judge model; that choice belongs to Feature 3 and must respect
    decision D8.

### Requirement 15: Collect traces and logs as evaluation evidence

**User Story:** As the maintainer, I want every agent run recorded in AWS observability, so that
AgentCore Evaluations and the failure log have real evidence to work from.

#### Acceptance Criteria

1. THE SAM template SHALL enable AgentCore observability tracing for the Harness and for the Gateway,
   so that agent steps, tool calls, tool arguments, policy decisions and per-step latency are recorded
   as spans in CloudWatch.
2. THE feature SHALL determine, from current AgentCore documentation, what configuration is required
   for those spans to be consumable by AgentCore Evaluations, and record it in `docs/testing.md`.
3. THE SAM template SHALL declare every log group it creates with an explicit retention period no
   longer than the `LogRetentionDays` parameter.
4. THE SAM template SHALL encrypt every log group that can receive question content or Reference_Chunk
   text with a customer-managed KMS key.
5. THE KMS key policy SHALL grant use of the key only to the CloudWatch Logs service principal for this
   account and region, to the stack's roles through `kms:ViaService` for DynamoDB, and to the
   account's administrative principal.
6. EACH Lambda the feature adds SHALL write to a log group the SAM template declares explicitly.
7. THE feature SHALL record in `docs/architecture.md` which signals are emitted automatically and which
   must be instrumented, including that token usage is not published automatically.
8. THE documentation SHALL state that spans can contain question content and are protected by
   encryption and retention rather than by redaction, and THE system SHALL NOT treat spans as
   content-free.

### Requirement 16: Update steering, Kiro configuration and repository hygiene

**User Story:** As the maintainer, I want the project's guidance and configuration to describe
ExamSpector, so that future work is steered by the target architecture rather than by the
application this was copied from.

#### Acceptance Criteria

1. THE `.kiro/steering/product.md` file SHALL describe ExamSpector's one defined job — investigate,
   repair and revalidate a multiple-choice question under enforced review policies — and SHALL
   describe the inherited review as the agent's first tool.
2. THE `.kiro/steering/security-policies.md` file SHALL describe the agent boundary, the nine rules,
   and the Inspection_Store as the only sanctioned persistence, with its encryption, TTL and
   per-Inspection scoping.
3. THE `.kiro/steering/security-policies.md` file SHALL state that the `/v1/reviews` path remains
   stateless and remains protected by its existing `AWS_IAM` authorization and throttling controls.
4. THE `.kiro/steering/roadmap.md` file SHALL describe the four features and the deferred streaming
   work, and SHALL show the Apache License 2.0, not MIT.
5. THE steering, skill and agent files SHALL contain no instruction to use an Agent_Framework and no
   reference to Koog or Dokimos except as an explicit prohibition.
6. THE `.kiro/hooks/article-maintenance.json` hook SHALL target the ExamSpector article and
   `docs/failure-log.md`.
7. THE `.kiro/hooks/security-review.json` hook and every other hook SHALL describe ExamSpector's
   persistence and boundary rules rather than the earlier review service's.
8. THE feature SHALL create the living article `docs/articles/building-examspector-managed-agent.md`
   from the outline in `docs/hackathon-requirements.md`, with a TODO marker for every section whose
   subject does not yet exist.
9. THE `.kiro/settings/mcp.json` configuration SHALL retain the `aws-docs` MCP server.
10. THE repository SHALL contain no credential, access key, token, password or private key.
11. THE `.gitignore` SHALL exclude `.env` files, `samconfig.local.toml`, `.aws-sam/`, build outputs,
    IDE build output under `bin/`, and IDE state.
12. THE feature SHALL NOT modify any file in the earlier review service's repository.
13. THE feature SHALL add no CI/CD pipeline definition.
14. THE repository SHALL contain no IDE build output copied from the earlier review service, including the
    `software/**/bin/` directories.

### Requirement 17: Keep the agent layer separable for reintegration

**User Story:** As the maintainer, I want the agent layer to be removable from and addable to
the earlier review service as modules, so that integrating it later does not mean copying an application again.

#### Acceptance Criteria

1. THE Agent_Modules SHALL be separate Gradle modules from the Inherited_Component modules.
2. THE Inherited_Component modules SHALL declare no dependency on any Agent_Module.
3. THE build SHALL include a test asserting that no Inherited_Component module depends on an
   Agent_Module.
4. WHEN the Agent_Modules are removed from `settings.gradle.kts`, THE remaining Inherited_Component
   modules SHALL build and pass their tests.
5. IF the remaining Inherited_Component modules fail to build or pass their tests with the
   Agent_Modules removed, THEN THE failure SHALL block the change from being merged.
6. THE agent's SAM resources SHALL be grouped and named so that they can be lifted into another
   template without editing the inherited review resources.
7. THE feature SHALL document in the provenance table which Agent_Modules would move into
   the earlier review service and what each would depend on there.
