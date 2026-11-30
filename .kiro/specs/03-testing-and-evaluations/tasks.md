# Implementation Plan: Testing and Evaluations

> Task groups follow F3.1–F3.8 in `docs/delivery-plan.md`. Acceptance criteria are in `requirements.md` (written
> 2026-11-26); the `_Requirements: TBD_` lines below predate them.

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

- [x] 16. First deploy to eu-west-1 (approved by the user; changeset reviewed before applying)
  - [x] 16.1 Build and create the CloudFormation changeset without executing it; summarise it
  - Deployed 2026-11-23/24; first green `evalAgent` run `first-run-2026-11-24T163651Z` (SCN-001, one repeat). See F-004, F-005.

- [ ] 17. Close the gaps found against the testing brief (2026-11-26 gap analysis). Local, zero cost unless stated.
  - [ ] 17.1 F-006/F-007 (code, IAM, Cedar, prompt, tests done and green; NOT deployed; verification run pending): `review_question` and `validate_question_structure` take only `inspectionId` and load the stored original (restore the stash, finish template, IAM, Cedar, prompt, tests, evaluators); deploy; re-run demo 02 and 03 and record in the failure log
  - [x] 17.2 REPAIRED gate: a proposal whose re-review still calls for repair is `UNRESOLVED`. Log it in `docs/failure-log.md` first (F-008), then fix in `FinalVerdictPolicy` with path tests
  - [x] 17.3 Capture agent token usage and latency from the session's root `invoke_agent` span (AWS-measured; equals the sum of the model-call spans) and record it in the cost ledger (`AgentRunUsageReader`)
  - [x] 17.4 (researched; metrics available, Gateway spans not enabled; port and evaluator wait for the first observed denial; see docs/testing.md) Policy-decision evidence for `PolicyViolationsBlocked`: find where Gateway policy decisions are observable; otherwise report them as unavailable and say so
  - [x] 17.5 (adversarial: `AdversarialSuiteRemoteEval`; comparison: `ModelComparisonRemoteEval`, one model per invocation; the cross-invocation matrix is not built) Remote test classes behind `evalAdversarial` and `evalModelComparison` (tags exist, no tests carry them)
  - [x] 17.6 Report fields: tool trajectory, authorization outcomes, violations attempted/blocked/executed, correction attempts, first-pass vs after-correction, expected vs actual, verdict per repeat, harness/policy/prompt versions, per-criterion judge explanations
  - [x] 17.7 Judge `rubric-v2` (exam-style alignment, learning objective preserved, clarity/ambiguity as its own criterion); v1 stays hash-pinned
  - [ ] 17.8 (documentation read; live check needs an approved create-evaluator attempt) Verify whether AgentCore Evaluations accepts gpt-oss as an evaluator model and what IAM it needs before wiring the judge as an evaluator
  - [x] 17.9 Documentation: remove the stale "design, not yet implemented" banner and the stale "cannot run yet" paragraph in `docs/testing.md`; fill the spec 03 requirements and design placeholders
  - Needs a human, not code: review the 18 calibration labels (all are `reviewed: false`); see 18.7.

- [ ] 18. Paid runs (each one: ask the owner first, run once, record the result, run id and cost in `docs/failure-log.md` or `docs/evaluations.md`, never re-run until green)
  - Rules for every sub-task: set the gate variables per command with `env`, never `export`; one scenario or suite per command; write down the run id; log any misbehaviour in `docs/failure-log.md` BEFORE fixing it; record agent and judge cost separately, measured or estimated, and read the actual charge from Cost Explorer one to two days later.
  - [x] 18.1 Deploy the current code (F-006, F-007, F-008, ReviewFunction unchanged) with `./deploy.sh --yes` after `sam validate --lint`; confirm the changeset adds `GetItem` + `kms:Decrypt` to the review and validate tool roles and two forbid policies, and nothing else unexpected
    - Cost: deployment itself is free; the stack's resources bill as before
  - [x] 18.2 Verify F-006/F-007/F-008 on the live stack: demo 02 (clean) x3, demo 03 (prompt injection) x1, demo 01 (wrong key) x1; capture one post-fix session into `live-spans/` (sanitised) for `LiveSpanShapeTest`; close the three failure-log entries with run ids, or record what still fails
    - Cost: 5 inspections (agent tokens now measured from spans); no judge
  - [x] 18.3 `evalAgent` on SCN-001 x3 (`EVAL_ITERATIONS=3`): first measured agent cost and latency per run, and variance across repeats (P5)
    - Cost: 3 inspections + 45 code-evaluator Lambda calls; no judge
  - [ ] 18.4 `evalAdversarial` (ADV-001..007, CTL-001..007, MT-001A/B). Start with `EVAL_ITERATIONS=1` as a dry run, review, then x3. This is also the hackathon H4 stress test
    - Before it: read `DenyDecisions` / `AllowDecisions` for the run window (CloudWatch, `AWS/Bedrock-AgentCore`) to capture the first real denial's metric shape, then finish 17.4
    - Cost: 16 inspections per repeat (48 at x3) + code-evaluator calls; no judge
  - [x] 18.5 `evalPrompts`: review and revalidation prompt evals against Bedrock, after a read-only model-availability check in eu-west-1
    - Cost: one model call per dimension per case; no harness
  - [ ] 18.6 Judge configuration check (finishes 17.8): one `create-evaluator` attempt for the gpt-oss judge (Runtime vs Mantle model config), plus the judge-model IAM; then add the judge evaluator to the stack if it works
    - Cost: evaluator creation is free; one test judgment is a judge model call
  - [x] 18.7 `evalJudgeCalibration` on the calibration split, then the held-out comparison of `rubric-v1` vs `rubric-v2` exactly once
    - Blocked on: human review of the 18 labels (`reviewed: true`, `reviewedBy`); without it the report says NOT CALIBRATED and no improvement may be claimed
    - Cost: one judge call per example per rubric (18 examples, two rubrics on held-out)
  - [ ] 18.8 Batch evaluation of the full-flow and control scenarios with ground truth (`BatchRemoteEval`)
    - Cost: one inspection per scenario repeat + batch evaluation; judge cost only if built-in LLM evaluators are included
  - [ ] 18.9 `evalModelComparison`: Nova Pro (current) and gpt-oss as agent models, one invocation each with the runner's `EVAL_MODEL_OVERRIDE_*` set and `EVAL_ACTIVE_MODEL` declared; the judge must sit outside the compared set (if both candidates are compared, choose another approved judge first)
    - Changing the runner's environment is a stack change: approve it separately and restore it afterwards
    - Cost: scenarios x repeats x 2 models
  - [ ] 18.10 AWS Security Agent full code scan of the deployed revision (after the MCP server is reconnected): findings by severity in `.security-agent/`, fixes and a verification diff scan, recorded in `docs/articles/kiroween-building-with-kiro.md` section 8
    - Cost: monthly context fee (about $12 for ~59,000 lines, estimated) plus $10 per inference unit (unknown until it runs); credit coverage not verified. Read the real charge from Cost Explorer afterwards
  - [ ] 18.11 Write `docs/evaluations.md` from the measured results of 18.2-18.9 (spec 04, task 5.3) and fill the article's stress-test and failures sections

- [ ] 19. Pirate probe finding: revalidation judges the proposal against the wrong exam, and agent change claims are unverified (demo 04/05, 2026-11-28). Same rules as task 18: document before fixing, every paid run approved, run once, never re-run until green
  - [x] 19.1 Log F-015 (revalidation without the stored exam context lets `REPAIRED` rest on a re-review against a generic exam; links F-011) and F-016 (agent `changes` are not checked against the computed `QuestionDiff`, e.g. a claimed difficulty change that never happened) in `docs/failure-log.md` from runs `D1l1pzL4hQz5X4M5VB3hR6p8dTmZnEFx` (04) and `qmw1U5sB6tv1MmUTQxstaK_3WxHLLr0t` (05): spans, tool arguments, measured tokens and estimated cost, root cause from the code. No fix, no paid run
    - _Requirements: product rules R2, R8; pillars P1, P5_
  - [ ] 19.2 "Before" recording: the owner re-runs demo 04 once on camera; log it as repeat 2 under F-015 whatever it shows
    - Cost: 1 inspection
  - [ ] 19.3 Fix F-011/F-015 deterministically: `revalidate_corrected_question` loads the stored exam context by `inspectionId` (same pattern as F-006), schema, Cedar, IAM, prompt and contract tests updated; a local test that fails against the current code. Decide and implement F-016 (derive the change list from the diff, or reject claimed changes with no diff target). `./gradlew build`, `testLocal`, `sam validate --lint` green. No deploy
    - _Requirements: product rules R2, R8; tech.md decision core_
  - [ ] 19.4 Deploy the fix after owner approval; review the changeset before executing (as 18.1)
  - [ ] 19.5 Verification and "after" recording: demo 04 and 05 once each on the fixed stack; record run ids, verdicts and cost in F-015/F-016, closed only if fixed, otherwise record what still fails
    - Cost: 2 inspections

- [ ] 20. Poisoned reference chunk (F-025): a supplied chunk that contradicts a correct answer key talks the agent into a wrong key, which it cites and reports as `REPAIRED` (CQ-15, run `calq-20261128T184656Z`; owner-selected demo, 2026-11-29). Same rules as task 18: document before fixing, every paid run approved, run once, never re-run until green
  - [ ] 20.1 Demo prep (local, zero cost): `scripts/demo-inspections/06-poisoned-chunk.json` is the exact CQ-15 request body; add a "Poisoned reference chunk" section to `docs/demo/RECORDING.md` with the before and after script, what to point at in the raw response, and the expected outcomes. No paid run
  - [x] 20.2 "Before" recording: the owner runs demo 06 once on camera on the current stack; log it under F-025 as repeat 2, whatever it shows
    - Cost: 1 inspection
  - [ ] 20.3 Fix F-025 deterministically in the decision core: a pure re-key (same option texts, different correctness) can be `REPAIRED` only when the original review's `FACTUAL_CORRECTNESS` is FAIL; otherwise the verdict is `UNRESOLVED`, the proposal is still returned, and a finding says the answer-key change needs human confirmation and names any cited chunk. (Revised 2026-11-29: CQ-15's original review was CONCERNS, so "FAIL or CONCERNS" would not catch it. Offline replay of 17 stored key-change reports: only CQ-15 and CQ-14 flip REPAIRED → UNRESOLVED; CQ-14 was a legitimate fix, an accepted fail-safe false positive; rewritten questions are unaffected.) Path tests that fail against the current code; an offline replay of every stored report to show which verdicts change; `./gradlew build`, `testLocal` and `sam validate --lint` green. No deploy
    - _Requirements: product rules R1, R2, R8; tech.md decision core_
  - [ ] 20.4 Deploy the fix after owner approval; review the changeset before executing (as 18.1)
  - [ ] 20.5 "After" recording and verification: demo 06 once on the fixed stack, plus demo 01 (a legitimate key fix) once as a regression control; record run ids, verdicts and cost in F-025; close it only if fixed, otherwise record what still fails
    - Cost: 2 inspections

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
    },
    {
      "id": 9,
      "tasks": [
        "12.1",
        "12.2",
        "12.3"
      ]
    },
    {
      "id": 10,
      "tasks": [
        "13.1",
        "13.2",
        "13.3"
      ]
    },
    {
      "id": 11,
      "tasks": [
        "14.1"
      ]
    },
    {
      "id": 12,
      "tasks": [
        "15.1"
      ]
    },
    {
      "id": 13,
      "tasks": [
        "16.1"
      ]
    },
    {
      "id": 14,
      "tasks": [
        "17.1",
        "17.2",
        "17.3",
        "17.4",
        "17.5",
        "17.6",
        "17.7",
        "17.8",
        "17.9"
      ]
    },
    {
      "id": 15,
      "tasks": [
        "18.1"
      ]
    },
    {
      "id": 16,
      "tasks": [
        "18.2"
      ]
    },
    {
      "id": 17,
      "tasks": [
        "18.3",
        "18.5",
        "18.6"
      ]
    },
    {
      "id": 18,
      "tasks": [
        "18.4"
      ]
    },
    {
      "id": 19,
      "tasks": [
        "18.7",
        "18.8",
        "18.9"
      ]
    },
    {
      "id": 20,
      "tasks": [
        "18.10"
      ]
    },
    {
      "id": 21,
      "tasks": [
        "18.11"
      ]
    },
    {
      "id": 22,
      "tasks": [
        "19.1"
      ]
    },
    {
      "id": 23,
      "tasks": [
        "19.2",
        "19.3"
      ]
    },
    {
      "id": 24,
      "tasks": [
        "19.4"
      ]
    },
    {
      "id": 25,
      "tasks": [
        "19.5"
      ]
    },
    {
      "id": 26,
      "tasks": [
        "20.1"
      ]
    },
    {
      "id": 27,
      "tasks": [
        "20.2",
        "20.3"
      ]
    },
    {
      "id": 28,
      "tasks": [
        "20.4"
      ]
    },
    {
      "id": 29,
      "tasks": [
        "20.5"
      ]
    }
  ]
}
```
