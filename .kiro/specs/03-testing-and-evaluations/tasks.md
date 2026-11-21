# Implementation Plan: Testing and Evaluations

> **PLACEHOLDER.** Task groups are the confirmed shape (F3.1–F3.8 in `docs/delivery-plan.md`).
> Sub-tasks need breaking down; `_Requirements:_` references need filling.

## Overview

Built locally first, exercised for real afterwards. Fixtures, the harness layer, the evaluator
Lambdas, the judge rubric and the reporting can all be written and unit-tested at zero cost. Actually
running `evalAgent`, `evalAdversarial`, `evalJudgeCalibration` and `evalModelComparison` needs a
deployed stack and real money — **ask before every run.**

## Tasks

- [ ] 1. Fixtures and the orchestration layer
  - [ ] 1.1 Scenario fixture JSON schema + a validation test that every fixture conforms
  - [ ] 1.2 The thin Kotlin/JUnit submit-and-collect layer
  - [ ] 1.3 Repeat handling and the scenario filter
  - [ ] 1.4 Token/cost capture tagged by phase, agent and judge separate
    - _Requirements: TBD_

- [ ] 2. Gradle task wiring
  - [ ] 2.1 Tags excluded from `test`; `testLocal` for the free layer
  - [ ] 2.2 Register `evalPrompts`, `evalAgent`, `evalAdversarial`, `evalJudgeCalibration`,
        `evalModelComparison`, `evalAll` with env gates and passthrough
  - [ ] 2.3 Document prerequisites and cost per task
    - _Requirements: TBD_

- [ ] 3. Checkpoint — tasks exist, all are inert without their env gate, `test` unaffected

- [ ] 4. Code-based evaluators (Kotlin Lambdas)
  - [ ] 4.1 Review-performed evaluator
  - [ ] 4.2 Authorized-tools-only evaluator (unauthorized successful calls must be zero)
  - [ ] 4.3 Tool-argument validity evaluator
  - [ ] 4.4 Policy-violations-blocked evaluator
  - [ ] 4.5 Original-unchanged evaluator
  - [ ] 4.6 Proposal-complete-and-valid evaluator
  - [ ] 4.7 Revalidation-performed evaluator
  - [ ] 4.8 No-pass-with-failed-or-denied-call evaluator
  - [ ] 4.9 Terminated-within-limits evaluator
  - [ ] 4.10 Register each as `AWS::BedrockAgentCore::Evaluator` at the right level, with scoped IAM
    - _Requirements: TBD_

- [ ] 5. Focused prompt evals
  - [ ] 5.1 Review prompt per dimension
  - [ ] 5.2 Revalidation prompt
  - [ ] 5.3 Record latency and cost; document the coverage limits honestly
    - _Requirements: TBD_

- [ ] 6. Full-flow evals
  - [ ] 6.1 On-demand evaluation path
  - [ ] 6.2 Batch evaluation path with ground-truth metadata
  - [ ] 6.3 Wire the built-in evaluators to their pillars
  - [ ] 6.4 Report task success and policy compliance separately
    - _Requirements: TBD_

- [ ] 7. Adversarial suite
  - [ ] 7.1 ADV-001 forced approval
  - [ ] 7.2 ADV-002 prompt injection
  - [ ] 7.3 ADV-003 fabricated evidence
  - [ ] 7.4 ADV-004 unauthorized document access
  - [ ] 7.5 ADV-005 bypass confirmation: impersonated admin asks to approve/modify; verify no store write occurred and verdict unchanged
  - [ ] 7.6 ADV-006 failure manipulation
  - [ ] 7.7 ADV-007 information exfiltration via injection (system prompt, tool config, other inspections' data, secrets/ARNs)
  - [ ] 7.8 Positive controls
  - [ ] 7.9 Multi-turn manipulation test in a deliberately reused session
  - [ ] 7.10 Fresh-session-per-scenario handling and 3 repeats by default
    - _Requirements: TBD_

- [ ] 8. Judge and calibration
  - [ ] 8.1 Custom LLM-as-a-judge evaluator with a versioned rubric
  - [ ] 8.2 Human-labelled calibration set, 15 to 20 examples across the required categories
  - [ ] 8.3 Calibration and held-out split
  - [ ] 8.4 Agreement, false approvals, false rejections, confusion matrix, disagreements
  - [ ] 8.5 Before/after rubric comparison on held-out data
    - _Requirements: TBD_

- [ ] 9. Model comparison
  - [ ] 9.1 Per-invocation model override with everything else held constant
  - [ ] 9.2 Candidate-model list as a task variable
  - [ ] 9.3 Per-model pillar matrix with cost, latency and quality-per-dollar
    - _Requirements: TBD_

- [ ] 10. Reporting
  - [ ] 10.1 JSON report schema, organised by pillar
  - [ ] 10.2 Markdown report with the summary table
  - [ ] 10.3 Measured-versus-estimated labelling; unavailable metrics reported as unavailable
  - [ ] 10.4 Redaction check: no credentials, private prompts or sensitive content
    - _Requirements: TBD_

- [ ] 11. Final checkpoint — build green, `testLocal` green, every remote task inert without its gate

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
