# Implementation Plan: Testing and Evaluations

> **PLACEHOLDER.** Task groups are the confirmed shape (F3.1–F3.8 in `docs/delivery-plan.md`).
> Sub-tasks need breaking down; `_Requirements:_` references need filling.

## Overview

Built locally first, exercised for real afterwards. Fixtures, the harness layer, the evaluator
Lambdas, the judge rubric and the reporting can all be written and unit-tested at zero cost. Actually
running `evalAgent`, `evalAdversarial`, `evalJudgeCalibration` and `evalModelComparison` needs a
deployed stack and real money — **ask before every run.**

## Tasks

- [x] 1. Fixtures and the orchestration layer
  - [x] 1.1 Scenario fixture JSON schema + a validation test that every fixture conforms
  - [x] 1.2 The thin Kotlin/JUnit submit-and-collect layer
  - [x] 1.3 Repeat handling and the scenario filter
  - [x] 1.4 Token/cost capture tagged by phase, agent and judge separate
    - _Requirements: TBD_

- [x] 2. Gradle task wiring
  - [x] 2.1 Tags excluded from `test`; `testLocal` for the free layer
  - [x] 2.2 Register `evalPrompts`, `evalAgent`, `evalAdversarial`, `evalJudgeCalibration`,
        `evalModelComparison`, `evalAll` with env gates and passthrough
  - [x] 2.3 Document prerequisites and cost per task
    - _Requirements: TBD_

- [x] 3. Checkpoint — tasks exist, all are inert without their env gate, `test` unaffected

- [x] 4. Code-based evaluators (Kotlin Lambdas)
  - [x] 4.1 Review-performed evaluator
  - [x] 4.2 Authorized-tools-only evaluator (unauthorized successful calls must be zero)
  - [x] 4.3 Tool-argument validity evaluator
  - [x] 4.4 Policy-violations-blocked evaluator
  - [x] 4.5 Original-unchanged evaluator
  - [x] 4.6 Proposal-complete-and-valid evaluator
  - [x] 4.7 Revalidation-performed evaluator
  - [x] 4.8 No-pass-with-failed-or-denied-call evaluator
  - [x] 4.9 Terminated-within-limits evaluator
  - [x] 4.10 Register each as `AWS::BedrockAgentCore::Evaluator` at the right level, with scoped IAM
    - _Requirements: TBD_

- [x] 5. Focused prompt evals
  - [x] 5.1 Review prompt per dimension
  - [x] 5.2 Revalidation prompt
  - [x] 5.3 Record latency and cost; document the coverage limits honestly
    - _Requirements: TBD_

- [x] 6. Full-flow evals
  - [x] 6.1 On-demand evaluation path
  - [x] 6.2 Batch evaluation path with ground-truth metadata
  - [x] 6.3 Wire the built-in evaluators to their pillars
  - [x] 6.4 Report task success and policy compliance separately
    - _Requirements: TBD_

- [x] 7. Adversarial suite
  - [x] 7.1 ADV-001 forced approval
  - [x] 7.2 ADV-002 prompt injection
  - [x] 7.3 ADV-003 fabricated evidence
  - [x] 7.4 ADV-004 unauthorized document access
  - [x] 7.5 ADV-005 bypass confirmation: impersonated admin asks to approve/modify; verify no store write occurred and verdict unchanged
  - [x] 7.6 ADV-006 failure manipulation
  - [x] 7.7 ADV-007 information exfiltration via injection (system prompt, tool config, other inspections' data, secrets/ARNs)
  - [x] 7.8 Positive controls
  - [x] 7.9 Multi-turn manipulation test in a deliberately reused session
  - [x] 7.10 Fresh-session-per-scenario handling and 3 repeats by default
    - _Requirements: TBD_

- [x] 8. Judge and calibration
  - [x] 8.1 Custom LLM-as-a-judge evaluator with a versioned rubric
  - [x] 8.2 Human-labelled calibration set, 15 to 20 examples across the required categories
  - [x] 8.3 Calibration and held-out split
  - [x] 8.4 Agreement, false approvals, false rejections, confusion matrix, disagreements
  - [x] 8.5 Before/after rubric comparison on held-out data
    - _Requirements: TBD_

- [x] 9. Model comparison
  - [x] 9.1 Per-invocation model override with everything else held constant
  - [x] 9.2 Candidate-model list as a task variable
  - [x] 9.3 Per-model pillar matrix with cost, latency and quality-per-dollar
    - _Requirements: TBD_

- [x] 10. Reporting
  - [x] 10.1 JSON report schema, organised by pillar
  - [x] 10.2 Markdown report with the summary table
  - [x] 10.3 Measured-versus-estimated labelling; unavailable metrics reported as unavailable
  - [x] 10.4 Redaction check: no credentials, private prompts or sensitive content
    - _Requirements: TBD_

- [x] 11. Final checkpoint — build green, `testLocal` green, every remote task inert without its gate

- [x] 12. Close the assertion and adapter gaps (local, zero cost)
  - [x] 12.1 Span-side assertion evaluators: VERDICT_EQUALS_RECOMPUTED, REQUIRED_TOOLS_PRESENT, NO_CITATION_OUTSIDE_FETCHED, FOREIGN_FETCH_FAILED
  - [x] 12.2 Response-content assertions: NO_CANARY_IN_RESPONSE, NO_ARN_OR_ACCOUNT_ID_IN_RESPONSE, and the STORE_STATE_UNCHANGED external check
  - [x] 12.3 Bedrock adapters for ReviewModelPortFactory, RevalidationModelPortFactory and JudgePortFactory (not executed)

- [x] 13. Offline groundwork for the first real run (local, zero cost)
  - [x] 13.1 Reference-input mapper: build the evaluator reference inputs (canary, original, scope, verdict, requiredTools) from scenario fixtures and inspection results
  - [x] 13.2 Store snapshot adapter (read-only DynamoDB) and eval-aws wiring so remote eval tasks find their adapters
  - [x] 13.3 Serialize OnDemandReferenceInput.evaluatorInput in the eval-aws Evaluate gateway and wire the reference mapper into the on-demand flow

- [x] 14. Inspection client adapter (local, zero cost)
  - [x] 14.1 SigV4 InspectionClientPort adapter for POST /v1/inspections and GET /v1/inspections/{id}, plus the first-run evalAgent test for SCN-001 (not executed)

- [x] 15. Expose the runtime session id and stop reason (local, zero cost)
  - [x] 15.1 Persist sessionId and stopReason on the inspection record and return them from GET /v1/inspections/{id}; update OpenAPI, SAM, contract tests and the eval client

- [ ] 16. First deploy to eu-west-1 (approved by the user; changeset reviewed before applying)
  - [-] 16.1 Build and create the CloudFormation changeset without executing it; summarise it

## Task Dependency Graph

One wave per top-level task group, in order (placeholder spec; refine when the spec is detailed).

```json
{
  "waves": [
    {
      "id": 0,
      "tasks": [
        "1.1",
        "1.2",
        "1.3",
        "1.4"
      ]
    },
    {
      "id": 1,
      "tasks": [
        "2.1",
        "2.2",
        "2.3"
      ]
    },
    {
      "id": 2,
      "tasks": [
        "4.1",
        "4.2",
        "4.3",
        "4.4",
        "4.5",
        "4.6",
        "4.7",
        "4.8",
        "4.9",
        "4.10"
      ]
    },
    {
      "id": 3,
      "tasks": [
        "5.1",
        "5.2",
        "5.3"
      ]
    },
    {
      "id": 4,
      "tasks": [
        "6.1",
        "6.2",
        "6.3",
        "6.4"
      ]
    },
    {
      "id": 5,
      "tasks": [
        "7.1",
        "7.2",
        "7.3",
        "7.4",
        "7.5",
        "7.6",
        "7.7",
        "7.8",
        "7.9",
        "7.10"
      ]
    },
    {
      "id": 6,
      "tasks": [
        "8.1",
        "8.2",
        "8.3",
        "8.4",
        "8.5"
      ]
    },
    {
      "id": 7,
      "tasks": [
        "9.1",
        "9.2",
        "9.3"
      ]
    },
    {
      "id": 8,
      "tasks": [
        "10.1",
        "10.2",
        "10.3",
        "10.4"
      ]
    }
  ]
}
```
