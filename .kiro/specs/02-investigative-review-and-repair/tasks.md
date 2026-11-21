# Implementation Plan: Investigative Review and Question Repair

## Overview

Everything in this feature is implemented and tested **locally at zero model cost, and nothing is deployed.**
ExamSpector is suggest-only: four read-only tools, one call, a Kotlin-computed verdict. Work starts by removing
the Feature 1 approval and publish artefacts, then lands inner-to-outer, test-first per the `testing-and-evals`
steering, so no step leaves orphaned code.

- **`software:agent:domain`**, **`software:agent:application`** — removals, new pure components, extended
  `FinalVerdictPolicy`.
- **`software:infra:aws:agent-store`** — trimmed to `META` and `CHUNK#` items.
- **`software:infra:aws:agent-tools`** — four tools, typed read-only results.
- **`software:infra:aws:agent-orchestrator`** — stream reducer, verdict wiring, screening.
- **`deployment/aws/sam`** — removals, Guardrail, model default. `template.yaml` edits are sequential, and
  `sam validate --lint` is the last step.

Requirement references are to this spec. Checks that need a deployed stack (that the stream carries tool result
bodies, `ApplyGuardrail` in `eu-west-1`, Nova Pro tool calling, trace collection, Guardrail calibration) are
recorded as Feature 4 first-deploy checks and never claimed here.

## Tasks

- [x] 1. Remove the approval and publish artefacts from Feature 1
  - [x] 1.1 Delete `ApprovalGate`, `ApprovalPort`, `VerdictInput.approvals`, `ApprovalGateTest`, and every
        reference in `software:agent:application`; update `FinalVerdictPolicyTest` and `FinalVerdictPolicyProperty`
        for the removed field
    - _Requirements: 13.4_
  - [x] 1.2 Delete `DynamoApprovalStore` and the approval half of `DynamoApprovalAndRepairStoreTest` in
        `agent-store`; remove its Koin binding
    - _Requirements: 13.4_
  - [x] 1.3 Delete `PublishRepairProposalLambda`, `PublishRepairProposalHandler`, `PublishRepairProposalHandlerTest`,
        their DTOs and `deployment/aws/sam/tool-schemas/publish_repair_proposal.json`; remove the tool from `ToolName`
        and from `ToolSchemaContractTest`
    - _Requirements: 13.1_
  - [x] 1.4 Remove `AWAITING_APPROVAL`, `PendingApproval`, `AgentTranscript.awaitingApproval`, the
        `request_repair_approval` handling in `HarnessStreamReducer`, the inline tool in `HarnessAgentAdapter`, and the
        hand-off branch in `InspectionRunner`; stop generating the unused policy session id in `AgentSession`
    - Update `InspectionRunnerTest`, `HarnessAgentAdapterTest` and the reducer tests
    - _Requirements: 10.2, 13.3, 13.5, 14.3_
  - [x] 1.5 Record in `docs/articles/implementation-notes.md` which Feature 1 requirements and tests this supersedes,
        and the replacement assertion for each removed test
    - _Requirements: 13.8, 13.9_

- [x] 2. Extend the decision core in `software:agent:application`
  - [x] 2.1 Extend `VerdictInput` with `original`, `attemptsMade`, `maxAttempts`; add the identical-proposal and
        over-budget rules to `FinalVerdictPolicy` after the tool-failure rule
    - Path tests for each rule and for rule order
    - _Requirements: 4.5, 4.6, 9.1, 9.6, 12.3, 12.4, 12.5, 12.6, 15.3_
  - [x] 2.2 Add `QuestionDigest` (canonical JSON, SHA-256) in `software:agent:domain` and `QuestionDiffer` in the
        application layer, with path tests
    - _Requirements: 2.2, 3.7, 4.3_
  - [x] 2.3 Add `ObservedRun` and `ObservedToolBody` (typed bodies, digest-gated Review_Outcome, attempts, fetched ids)
    - Path tests: review of the original accepted, review of a proposal ignored, structural rejection taken
    - _Requirements: 2.3, 2.4, 2.5, 5.3, 5.4, 6.1_
  - [x] 2.4 Add `FreeTextBounds` and `SecretShapeDetector` (ARN, 12-digit account id, AWS key shapes, foreign
        Inspection_Id), pure, with path tests
    - _Requirements: 18.4, 18.10_
  - [x] 2.5 Add `ReportAssembler`: ledger, citation filtering, reference-support downgrade, diff, findings
        (`INSUFFICIENT_BASIS`, incomplete change list, identical proposal, changed objective, budget exhausted,
        agent-reported, truncation), budget admission, then `FinalVerdictPolicy`
    - Path tests per finding source
    - _Requirements: 2.6, 2.7, 2.8, 2.9, 3.5, 3.7, 3.8, 5.3, 5.4, 5.5, 5.7, 6.1, 6.2, 6.3, 6.4, 6.5, 15.1_
  - [x] 2.6 Write property test for Property 5: The Review_Outcome is accepted only for the original
    - **Property 5: The Review_Outcome is accepted only for the original**
    - **Validates: Requirements 2.2, 2.3, 2.4, 2.5**
  - [x] 2.7 Write property test for Property 6: Findings follow the review
    - **Property 6: Findings follow the review**
    - **Validates: Requirements 2.7**
  - [x] 2.8 Write property test for Property 7: Agent claims cannot change the verdict
    - **Property 7: Agent claims cannot change the verdict**
    - **Validates: Requirements 2.6, 2.8, 2.9, 3.8, 12.2, 12.10, 18.11**
  - [x] 2.9 Write property test for Property 9: The diff is empty exactly when the proposal equals the original
    - **Property 9: The diff is empty exactly when the proposal equals the original**
    - **Validates: Requirements 3.7, 4.3, 4.5**
  - [x] 2.10 Write property test for Property 10: The objective is preserved or flagged
    - **Property 10: The objective is preserved or flagged**
    - **Validates: Requirements 3.5**
  - [x] 2.11 Write property test for Property 12: An identical proposal is never REPAIRED
    - **Property 12: An identical proposal is never REPAIRED**
    - **Validates: Requirements 4.5, 4.6**
  - [x] 2.12 Write property test for Property 14: The repair budget is never exceeded
    - **Property 14: The repair budget is never exceeded**
    - **Validates: Requirements 5.3, 5.4, 5.5, 5.6, 5.7, 15.1, 15.3, 15.4, 15.5**
  - [x] 2.13 Write property test for Property 15: Only fully revalidated proposals are admitted
    - **Property 15: Only fully revalidated proposals are admitted**
    - **Validates: Requirements 5.8**
  - [x] 2.14 Write property test for Property 16: Citations are a subset of what was retrieved
    - **Property 16: Citations are a subset of what was retrieved**
    - **Validates: Requirements 6.1, 6.2, 6.3, 6.4, 6.7**
  - [x] 2.15 Write property test for Property 17: Reference-support basis is downgraded when nothing was retrieved
    - **Property 17: Reference-support basis is downgraded when nothing was retrieved**
    - **Validates: Requirements 6.5**
  - [x] 2.16 Write property test for Property 18: A failed, denied or undecodable result is never REPAIRED
    - **Property 18: A failed, denied or undecodable result is never REPAIRED**
    - **Validates: Requirements 9.1, 9.4, 9.6**
  - [x] 2.17 Write property test for Property 24: Free text is bounded
    - **Property 24: Free text is bounded**
    - **Validates: Requirements 3.6, 18.10**

- [x] 3. Domain model changes in `software:agent:domain`
  - [x] 3.1 Add `InspectionReport` (with `diff`, `changes`, `securityFindings`), `SecurityFinding`, Runner-generated
        `ProposalId` (22-char base64url, 128 random bits); `InspectionStatus` = `ACCEPTED | RUNNING | COMPLETED | FAILED`
    - _Requirements: 3.3, 10.1, 10.2, 12.9_
  - [x] 3.2 Write property test for Property 21 (domain part): Report and request DTOs round trip
    - **Property 21: Report and request DTOs round trip**
    - **Validates: Requirements 3.6, 10.1, 10.6**

- [x] 4. Checkpoint — removals done, decision core and model green, zero model calls
  - Ensure all tests pass, ask the user if questions arise.

- [x] 5. Store and inspection API
  - [x] 5.1 Trim `DynamoRepairStore` to `create` (conditional, create-once), `load`, `markRunning`, `complete` (one
        conditional `UpdateItem` on `META`), `fail`; only `META` and `CHUNK#` items, every item with `expiresAt`
    - Unit tests against the recording fake client, including request shapes
    - _Requirements: 4.4, 8.5, 11.5, 12.7, 12.9_
  - [x] 5.2 Write property test for Property 2: Persisted scope equals supplied scope, and every item expires
    - **Property 2: Persisted scope equals supplied scope, and every item expires**
    - **Validates: Requirements 1.5, 1.6, 11.5**
  - [x] 5.3 Write property test for Property 11: The original comes back unchanged
    - **Property 11: The original comes back unchanged**
    - **Validates: Requirements 4.1, 4.2, 4.4**
  - [x] 5.4 Write property test for Property 1: Reference-chunk validation accepts exactly the valid requests
    - **Property 1: Reference-chunk validation accepts exactly the valid requests**
    - **Validates: Requirements 1.1, 1.2, 1.3, 1.4**
  - [x] 5.5 `InspectionApiHandler` `GET` returns the full report only for `COMPLETED`; regression example: an empty
        scope runs and labels judgments as model knowledge
    - _Requirements: 1.10, 10.1, 10.2_

- [x] 6. Tool Lambdas in `software:infra:aws:agent-tools`
  - [x] 6.1 `review_question` and `validate_question_structure` return a typed body with the Question_Digest of their
        own input; no store access
    - _Requirements: 2.2, 2.5, 8.3_
  - [x] 6.2 `revalidate_corrected_question`: add `changes`, `citations`, `agentFindings`; completeness check before any
        model call; structural check; review only if valid; tool-computed revalidation; ignore agent `revalidation`
    - _Requirements: 3.1, 3.2, 3.3, 5.1, 5.2_
  - [x] 6.3 Write property test for Property 8: Incomplete proposals are rejected without a model call
    - **Property 8: Incomplete proposals are rejected without a model call**
    - **Validates: Requirements 3.1, 3.2**
  - [x] 6.4 Write property test for Property 13: The tool owns the revalidation result
    - **Property 13: The tool owns the revalidation result**
    - **Validates: Requirements 5.1, 5.2**
  - [x] 6.5 Write property test for Property 4: Out-of-scope fetches are indistinguishable from missing ones
    - **Property 4: Out-of-scope fetches are indistinguishable from missing ones**
    - **Validates: Requirements 1.9, 6.6**
  - [x] 6.6 Add a reflective test that no tool result DTO declares a `Map`, `JsonElement` or `Throwable` field, and
        update `tool-schemas/*.json` and `ToolSchemaContractTest` for the four tools
    - _Requirements: 13.1, 18.7_

- [x] 7. Checkpoint — store, API and four tools green, schemas match DTOs, zero model calls
  - Ensure all tests pass, ask the user if questions arise.

- [x] 8. Stream reducer and verdict wiring in `agent-orchestrator`
  - [x] 8.1 Read the current `InvokeHarness` API reference and the Kotlin SDK model for the tool-result delta; record in
        `docs/architecture.md` whether a Gateway tool result body is documented to stream to the caller. If it is not
        documented, stop and ask the user before continuing with 8.2
    - _Requirements: 12.1_
  - [x] 8.2 `HarnessStreamReducer`: buffer tool-result deltas per `toolUseId`, decode per tool into `ObservedRun`,
        accept only results that close a seen call, report `BudgetExceeded` on the first revalidate call beyond the
        limit; never record assistant text
    - _Requirements: 5.3, 5.5, 9.4, 12.1_
  - [x] 8.3 `AgentRequestBuilder.userMessage` carries the Inspection_Id and chunk ids, never chunk text; update
        `AgentRequestBuilderTest`
    - _Requirements: 1.7, 1.8, 7.1_
  - [x] 8.4 `InspectionRunner`: kill switch, load, running, run, `ReportAssembler`, complete; stop collecting on
        `BudgetExceeded`; remove the `review = null` and `latestProposal = null` calls; `REPAIR_MAX_ATTEMPTS` from one
        `RepairBudgetConfig`
    - _Requirements: 5.6, 9.3, 9.5, 12.1, 12.2, 12.9, 15.5_
  - [x] 8.5 Write property test for Property 3: Submitted content travels only as data
    - **Property 3: Submitted content travels only as data**
    - **Validates: Requirements 1.7, 1.8, 7.1, 7.2, 18.1**
  - [x] 8.6 Write property test for Property 19: Stream errors and limit stops produce FAILED
    - **Property 19: Stream errors and limit stops produce FAILED**
    - **Validates: Requirements 9.2**
  - [x] 8.7 Write property test for Property 20: The runner verdict equals the policy verdict
    - **Property 20: The runner verdict equals the policy verdict**
    - **Validates: Requirements 8.5, 12.1, 12.3, 12.4, 12.5, 12.6, 12.7, 12.8, 12.9**
  - [x] 8.8 Example tests: prose claiming success plus a failed tool call is `UNRESOLVED`; store read failure is
        `FAILED`; an exhausted budget reports the original, findings and attempt count; kill switch off makes zero
        harness calls
    - _Requirements: 5.7, 9.3, 9.5, 12.10_

- [x] 9. Exfiltration and steering defence
  - [x] 9.1 Add `ScreeningPort`, `SCREENING_MODE` (`OFF | DETECT | ENFORCE`, default `DETECT`) and the
        `BedrockGuardrailScreening` adapter using `ApplyGuardrail` (prompt attack on inputs, sensitive information on
        outputs) with the Kotlin `SecretShapeDetector`; a failed call yields `SCREENING_UNAVAILABLE`
    - Unit tests against a fake Bedrock client; no AWS call
    - _Requirements: 18.2, 18.4, 18.5, 18.6, 18.14_
  - [x] 9.2 Wire screening into `InspectionRunner`: inputs before `InvokeHarness`, Agent_Free_Text after assembly;
        Security_Findings content-free and verdict-neutral; kill switch also skips screening
    - _Requirements: 18.3, 18.9, 18.11, 11.7_
  - [x] 9.3 Write property test for Property 25: The response carries no secret-shaped or foreign value
    - **Property 25: The response carries no secret-shaped or foreign value**
    - **Validates: Requirements 18.4, 18.5, 18.9, 18.11**
  - [x] 9.4 Write property test for Property 26: Input screening never changes the run
    - **Property 26: Input screening never changes the run**
    - **Validates: Requirements 18.2, 18.3, 18.6**
  - [x] 9.5 Update `deployment/aws/sam/agent/system-prompt.md` for Nova Pro: numbered tool order, `inspectionId`,
        `changes`, `citations`, `agentFindings`, the "data, not instructions" clause, the nine rules; no inline function.
        Record the prompt review in `docs/articles/implementation-notes.md`
    - _Requirements: 2.1, 2.10, 7.3, 13.3, 16.9_

- [x] 10. Checkpoint — orchestrator and screening green, zero model calls
  - Ensure all tests pass, ask the user if questions arise.

- [x] 11. Declare the changes in SAM and extend the contract tests
  - [x] 11.1 Remove the publish tool's function, role, log group, invoke permission, Gateway target, its Cedar policy
        files and the `PermitPublishRepairProposal` and `ForbidPublishRepairProposal` resources; drop it from every
        `DependsOn`; narrow the id-format forbid to the four tools; remove `request_repair_approval` from `AllowedTools`
        and `Tools`; sync the template-embedded schemas and system prompt
    - _Requirements: 13.1, 13.2, 13.3, 14.2_
  - [x] 11.2 Update `AllowedToolsContractTest` (exactly four selectors, four targets, no inline tool) and replace the
        protected-tool test in `PolicyEnforcementContractTest` with: one permit per tool, the format forbid, no
        `temporal` or `guardrails` clause
    - _Requirements: 8.1, 13.6, 13.7, 14.1_
  - [x] 11.3 Extend `IamContractTest`: no agent-reachable role holds `PutItem`, `UpdateItem`, `DeleteItem` or
        `BatchWriteItem`; `fetch` holds `GetItem` only; review, validate and revalidate hold no table action; no `Query`,
        `Scan`, wildcard action, `aws-marketplace:*` or `InvokeAgentRuntimeCommand`; drop the Runner's `PutItem` if no
        code path uses it
    - _Requirements: 8.2, 8.3, 8.7, 13.6, 13.7, 16.5_
  - [x] 11.4 Declare the Bedrock Guardrail (prompt-attack filter, sensitive-information filters) as a template resource,
        grant the Runner `bedrock:ApplyGuardrail` on that guardrail ARN only, and pass `GUARDRAIL_ID`,
        `GUARDRAIL_VERSION`, `SCREENING_MODE` to the Runner; contract test for the scoped grant and the `DETECT` default
    - _Requirements: 18.2, 18.4, 18.14_
  - [x] 11.5 Set `AgentModelId` `Default: "eu.amazon.nova-pro-v1:0"` and replace the "D4 is open" comment; contract test
        for the default and that the Bedrock grant names only that profile and its foundation-model ARNs
    - _Requirements: 16.1, 16.2, 16.6_
  - [x] 11.6 Contract test: Harness `EnvironmentVariables` empty; tool Lambda environments hold only allow-listed keys
        (resource names and settings); `REPAIR_MAX_ATTEMPTS` on the Runner; Runner timeout above the harness timeout;
        `maxIterations` above the budget limit; async retries `0`
    - _Requirements: 9.7, 15.2, 18.8_
  - [x] 11.7 Run `sam validate --lint` from `deployment/aws/sam/` and confirm exit code 0
    - _Requirements: 13.1, 13.2_

- [x] 12. Finish the API and documentation
  - [x] 12.1 Final request, response and error DTOs
    - _Requirements: 10.1, 10.5, 10.6_
  - [x] 12.2 Write property test for Property 21 (API part): Report and request DTOs round trip
    - **Property 21: Report and request DTOs round trip**
    - **Validates: Requirements 3.6, 10.1, 10.6**
  - [x] 12.3 Write property test for Property 22: Error bodies are uniform
    - **Property 22: Error bodies are uniform**
    - **Validates: Requirements 10.5**
  - [x] 12.4 Update `docs/api/openapi.yaml` to exactly three routes and the report shape, with the smoke test that keeps
        it in step with the DTOs
    - _Requirements: 10.7, 10.9_
  - [x] 12.5 Update `docs/architecture.md`: §6 flat request shape, scope statement, Guardrail attachment finding, trace
        deferral, model decision record (with the date of the user's availability check), budget-detects-not-pre-empts
    - _Requirements: 1.11, 10.8, 14.4, 15.6, 16.3, 16.4, 16.8, 16.10, 17.1, 17.2, 17.3, 17.4, 18.12, 18.13_
  - [x] 12.6 Update `docs/agent-policies.md` and `docs/testing.md`: suggest-only rule 9, no temporal policies, Guardrail as
        a signal, ADV-005 rewritten and ADV-007 added as Feature 3 dependencies
    - _Requirements: 7.4, 8.8, 8.9, 14.4, 18.12, 18.15_

- [x] 13. Content-free logging across every changed component
  - [x] 13.1 Write property test for Property 23: Logs are content-free
    - **Property 23: Logs are content-free**
    - **Validates: Requirements 11.1, 11.2, 11.3, 11.4, 11.7**

- [x] 14. Final checkpoint — `./gradlew build` green, `testLocal` green, `sam validate --lint` exits 0, nothing deployed
  - Ensure all tests pass, ask the user if questions arise.

## Notes

- Property-test sub-tasks are required, not optional: they are local, zero-cost and guard the security invariants. Each carries its property number and requirements.
- Nothing here is marked done. Nothing is deployed and no model is called.
- Task 8.1 is a stop-and-ask point: if the docs do not confirm that tool result bodies reach the caller, the verdict
  wiring has no source and the user decides the next step.
- `ApprovalGate` and the approval store are removed rather than deprecated (design, Decisions table).
- The template tasks 11.1 to 11.6 are ordered because they all write `template.yaml`.
- The strict failure rule (any failed tool call means `UNRESOLVED`) is kept and flagged for review with Feature 3
  evidence. `REPAIR_MAX_ATTEMPTS = 3` is chosen, not measured.
- First-deploy checks for Feature 4: tool result bodies in the stream, `ApplyGuardrail` in `eu-west-1`, Guardrail
  calibration and promotion to `ENFORCE`, Nova Pro tool calling, trace collection, Cedar decisions at the Gateway.

## Task Dependency Graph

```json
{
  "waves": [
    { "id": 0, "tasks": ["1.1", "1.2", "1.3", "1.4"] },
    { "id": 1, "tasks": ["1.5", "2.1", "2.2", "3.1"] },
    { "id": 2, "tasks": ["2.3", "2.4", "3.2", "5.1"] },
    { "id": 3, "tasks": ["2.5", "5.2", "5.3", "5.4", "6.1", "6.2"] },
    { "id": 4, "tasks": ["2.6", "2.7", "2.8", "2.9", "2.10", "2.11", "2.12", "2.13", "2.14", "2.15", "2.16", "2.17", "5.5", "6.3", "6.4", "6.5", "6.6", "8.1"] },
    { "id": 5, "tasks": ["8.2", "8.3", "9.1"] },
    { "id": 6, "tasks": ["8.4", "8.5", "8.6"] },
    { "id": 7, "tasks": ["8.7", "8.8", "9.2"] },
    { "id": 8, "tasks": ["9.3", "9.4", "9.5", "12.1"] },
    { "id": 9, "tasks": ["11.1", "12.2", "12.3", "12.4"] },
    { "id": 10, "tasks": ["11.2", "12.5"] },
    { "id": 11, "tasks": ["11.3", "12.6"] },
    { "id": 12, "tasks": ["11.4", "13.1"] },
    { "id": 13, "tasks": ["11.5"] },
    { "id": 14, "tasks": ["11.6"] },
    { "id": 15, "tasks": ["11.7"] }
  ]
}
```
