# Implementation Plan: ExamSpector Foundation and Managed Harness

> **PLACEHOLDER.** Task groups are the confirmed shape of the work (F1.1–F1.9 in
> `docs/delivery-plan.md`). Sub-tasks still need breaking down, and `_Requirements:_` references need
> filling once the acceptance criteria exist. **Blocked on D1 and D2** — the rename cannot start until
> the names are agreed.

## Overview

Work lands inner-to-outer so no step leaves orphaned code:

- **`software:domain`** — the repair model. Pure Kotlin.
- **`software:application`** — the deterministic decision core and the new ports. No AWS, no model, no
  agent framework.
- **`software:infra:aws:tools`** — the Kotlin tool Lambdas, two of which wrap inherited code
  unchanged.
- **`software:infra:aws:agent`** — the orchestrator.
- **`deployment/aws/sam`** — Gateway, targets, policy engine, policies, harness, endpoint.

Test-first per the `testing-and-evals` steering: each decision-core component ships with its path
tests before anything wires it, and the configuration-contract tests land with the SAM resources they
assert. Everything in this feature runs locally at **zero model cost** — no remote calls, no
deployment. Deployment is Feature 4 and needs explicit approval.

## Tasks

- [x] 1. Establish the ExamSpector identity _(blocked on D1)_
  - [x] 1.1 Rename root project, base package, and artifact names
  - [x] 1.2 Rename SAM stack, function names, and log groups with no collision with the earlier service's resource names
  - [x] 1.3 Add attribution: retain `LICENSE`, add NOTICE/README derivation section
  - [x] 1.4 Add the module provenance table marking each module inherited or new
  - [x] 1.5 Rewrite `README.md` for ExamSpector
  - [x] 1.6 Verify the full inherited test suite is still green after the rename
    - _Requirements: TBD_

- [x] 2. Checkpoint — build green, inherited tests pass, no name collisions

- [x] 3. Complete the steering and Kiro configuration rewrite _(blocked on D1, D2)_
  - [x] 3.1 Rewrite `product.md` for the investigate-and-repair agent
  - [x] 3.2 Rewrite `roadmap.md`, including the Apache 2.0 badge correction
  - [x] 3.3 Rewrite `security-policies.md` for the agent boundary and the revised persistence posture
    - _Note: the Koog/Dokimos to AgentCore rewrite of `tech.md`, `testing-and-evals.md`,
      `structure.md`, both skills and the reviewer agent is already done._
    - _Requirements: TBD_

- [x] 4. Add the repair domain model in `software:domain`
  - [x] 4.1 `ProposedQuestion`, `RepairProposal`, `QuestionDiff`
  - [x] 4.2 `Finding`, `RepairVerdict`, `EvidenceCitation`
  - [x] 4.3 Property test: a proposal is always a complete question, never a patch
    - _Requirements: TBD_

- [x] 5. Add the deterministic decision core in `software:application`
  - [x] 5.1 `ReviewScope` + path tests (in-scope vs out-of-scope chunk ids)
  - [x] 5.2 `RepairBudget` + path tests at the boundaries (last allowed, one past, zero budget)
  - [x] 5.3 `RepairDecision` + path tests (review-only path vs repair path)
  - [x] 5.4 `EvidenceLedger` + path tests (unsupported citations stripped, basis downgraded)
  - [x] 5.5 `RevalidationGate` + path tests (no repaired verdict without structural check and review)
  - [x] 5.6 `ApprovalGate` + path tests (blocked without approval, bound to one repair id)
  - [x] 5.7 `FinalVerdictPolicy` + exhaustive path tests over structural x review x tool-failure x
        approval, including "tool failure never yields PASS"
  - [x] 5.8 `FindingLedger` and the new ports (`ReferenceChunkPort`, `RepairStorePort`,
        `ApprovalPort`, `AgentPort`)
  - [x] 5.9 Architecture test: no AWS, no model, no agent framework in domain or application
    - _Requirements: TBD_

- [x] 6. Checkpoint — decision core complete, all path tests pass, zero model calls

- [x] 7. Build the Kotlin tool Lambdas in `software:infra:aws:tools`
  - [x] 7.1 `validate_question_structure` wrapping inherited `QuestionStructure` unchanged
  - [x] 7.2 `review_question` wrapping inherited `ReviewQuestionUseCase` unchanged
  - [x] 7.3 `fetch_reference_chunk` with the Kotlin scope check
  - [x] 7.4 `revalidate_corrected_question`
  - [x] 7.5 `publish_repair_proposal` (protected; approval verified before any write)
  - [x] 7.6 Author the MCP tool schemas
  - [x] 7.7 Contract tests: every tool schema matches its Kotlin DTO
    - _Requirements: TBD_

- [x] 8. Declare the agent boundary in SAM
  - [x] 8.1 `Gateway` + one `GatewayTarget` per tool
  - [x] 8.2 `PolicyEngine` attached in `ENFORCE`, plus the baseline policies
  - [x] 8.3 `Harness` + `HarnessEndpoint` with the explicit `allowedTools` allowlist and explicit
        `maxIterations` / `maxTokens` / `timeoutSeconds`
  - [x] 8.4 Least-privilege execution role with `aws:SourceAccount` / `aws:SourceArn` conditions
  - [x] 8.5 Confirm `bedrock-agentcore:InvokeAgentRuntimeCommand` is granted nowhere
  - [x] 8.6 `sam validate --lint` exits 0
    - _Requirements: TBD_

- [x] 9. Build the orchestrator in `software:infra:aws:agent`
  - [x] 9.1 `POST /v1/inspections` handler (buffered JSON; streaming is deferred)
  - [x] 9.2 Strip every caller-supplied harness override
  - [x] 9.3 Generate the runtime session id (at least 33 characters) and the policy session id
  - [x] 9.4 Consume the streamed harness response and assemble the report via the decision core
  - [x] 9.5 SnapStart priming with a real construction site
  - [x] 9.6 Priming **wiring** test, reflective, separate from the behaviour test
  - [x] 9.7 Property test: server owns every AI parameter; no caller field reaches the harness
    - _Requirements: TBD_

- [x] 10. Add the configuration-contract tests
  - [x] 10.1 `allowedTools` holds exactly the expected selectors and none of the dangerous ones
  - [x] 10.2 Execution limits are all set explicitly
  - [x] 10.3 Policy engine is `ENFORCE`; every protected tool has a covering policy
  - [x] 10.4 No IAM statement grants `InvokeAgentRuntimeCommand`; no wildcard IAM anywhere
  - [x] 10.5 Wire up the `testLocal` Gradle task
    - _Requirements: TBD_

- [x] 11. Investigate the open questions and record the findings
  - [x] 11.1 Do harness lifecycle hooks offer an additional enforcement seam?
  - [x] 11.2 D7 — can Cedar/Dogwood decisions be unit tested offline from the JVM?
  - [x] 11.3 Update `docs/testing.md` with the answers, claiming nothing unverified
    - _Requirements: TBD_

- [x] 12. Bootstrap the living article
  - [x] 12.1 Create `docs/articles/building-examspector-managed-agent.md` from the outline in
        `docs/hackathon-requirements.md`, with TODOs for what does not exist yet
  - [x] 12.2 Repoint `.kiro/hooks/article-maintenance.json` at it
  - [x] 12.3 Reset `docs/articles/implementation-notes.md` for ExamSpector
    - _Requirements: TBD_

- [x] 13. Final checkpoint — `./gradlew build` green, `testLocal` green, `sam validate --lint` 0,
      nothing deployed
