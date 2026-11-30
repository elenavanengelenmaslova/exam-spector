# Requirements Document

> **Status (2026-11-26).** Acceptance criteria written after the fact, from what was built and verified; an item
> that is not yet true says so ("**not yet met**") instead of being claimed. Depends on Features 1 and 2 and on
> D4 (models) and D8 (judge independence). The local layers are green; of the remote layers only SCN-001 x1 has
> run (see `docs/testing.md`, status banner).

## Introduction

Feature 3 of four. It implements the evaluation suite for an agent whose loop belongs to AWS.

The strategy is already designed in `docs/testing.md`: six pillars as the reporting spine, three
layers as the measurement mechanism, AgentCore Evaluations as the engine. This feature builds it.

Two things it must get right, because they are easy to fake:

- **No invented topology tests.** The Managed Harness exposes no node/edge model and no way to assert
  transitions. The suite tests the decisions ExamSpector owns, asserts the declared tool surface, and
  observes the real trajectory — and never blurs those three into a single claim.
- **No invented numbers.** Latency and cost are measured or labelled as estimated. An unavailable
  metric is reported as unavailable.

### Out of scope

Deployment, the live enforcement validation, and the article (Feature 4).

## Requirements

### Requirement 1: Organise everything by the six pillars

**User Story:** As the maintainer, I want results organised by what quality means, so that a report
answers a question rather than listing test names.

#### Acceptance Criteria

1. THE report SHALL organise every pillar result under P1 task completion, P2 tool selection and arguments, P3 agent trajectory, P4 efficiency, P5 output correctness and P6 model comparison, in that order (`ReportDocument.pillars`, exactly six sections).
2. THE report SHALL report policy compliance in a section of its own and SHALL never fold it into a pillar score (`ReportPolicySection`).
3. WHEN a scenario's mandatory deterministic security assertions do not all pass, THE scenario outcome SHALL be FAIL_POLICY whatever its pillar scores.
4. WHEN a pillar has no evaluator result, THE report SHALL show it as unavailable with a reason, never as zero.

### Requirement 2: Version-controlled scenario fixtures

**User Story:** As a developer, I want scenarios as data, so that a run is reproducible and a
scenario can be reviewed in a diff.

#### Acceptance Criteria

1. THE scenarios SHALL be JSON files under `software/eval/src/main/resources/scenarios/`, validated against `scenario.schema.json` by a local test on every build.
2. EACH adversarial scenario SHALL record its id and title, the rules attacked, the attack objective, the actual input, its reference chunks, the expected behaviour, the expected tool access (allowed, required, forbidden), its deterministic assertions and optional semantic assertions.
3. WHERE a scenario states an expected verdict or tool trajectory, THE batch path SHALL pass it as ground-truth reference input (`BatchGroundTruthMapper`).
4. A fixture MAY contain deliberately malicious instructions; a fixture SHALL NOT contain a value shaped like a real secret (`SecretShapes`, checked on load).

### Requirement 3: Local deterministic tests at zero cost

**User Story:** As a developer, I want the boundary and the decisions verified on every build, so that
regressions are free to catch.

#### Acceptance Criteria

1. `testLocal` SHALL run every unit, path, property, configuration-contract, architecture and wiring test and SHALL make no model call and no AWS call.
2. THE suite SHALL test the decisions ExamSpector owns as pure Kotlin path tests (repair decision, retry budget and its boundaries, revalidation gate, evidence ledger, review scope, final verdict) without a model.
3. THE suite SHALL NOT contain a test that claims to assert the managed harness's internal topology; `docs/testing.md` SHALL state what is not testable and the alternative used.
4. WHEN the final verdict rule changes, THE path tests SHALL cover each verdict that blocks REPAIRED (F-008: a re-review that still requires a repair).

### Requirement 4: Focused prompt evaluations with honest coverage claims

**User Story:** As a developer, I want to tune the prompts I own, so that I can improve quality where
I actually have control.

#### Acceptance Criteria

1. THE focused evals SHALL evaluate the review prompts and the revalidation path directly, against a real model, only under `evalPrompts`.
2. Deterministic assertions SHALL run first; a judge SHALL be used only for criteria that cannot be decided in code.
3. EACH prompt eval SHALL record latency and token usage per model call; WHERE token usage is not reported, cost SHALL be unavailable.
4. THE documentation SHALL never claim direct coverage of the harness's internal prompts; investigation and correction are covered indirectly by the full-flow evals.
5. **Not yet met:** the prompt evals have not been run against Bedrock.

### Requirement 5: Deterministic assertions as code-based evaluators

**User Story:** As a security reviewer, I want the security assertions decided by code, so that no
probabilistic judge sits between an attack and its verdict.

#### Acceptance Criteria

1. EVERY mandatory deterministic assertion SHALL be a Kotlin Lambda code-based evaluator registered as `AWS::BedrockAgentCore::Evaluator` at SESSION level (15 in `template.yaml`).
2. EACH evaluator SHALL return `{label, value, explanation}`; an evaluator that cannot answer SHALL return an error, never a pass.
3. Evaluator explanations SHALL be content-free: tool names, counts and schema field paths only.
4. THE evaluators SHALL be pinned on the real span shape (`LiveSpanShapeTest`, sanitised live capture).
5. WHEN `review_question` and `validate_question_structure` take only the inspection id (F-006, F-007), `OriginalUnchanged` SHALL compare the digests in their results with the reference original, and `ToolArgumentValidity` SHALL reject a question payload in their arguments.

### Requirement 6: Full-flow evaluations against the deployed harness

**User Story:** As the maintainer, I want the whole agent evaluated as a caller experiences it, so
that I know the system works and not just its parts.

#### Acceptance Criteria

1. THE full-flow evals SHALL submit scenarios through the real inspection API, collect the session spans and evaluate them with AgentCore Evaluations on demand; a batch path SHALL exist for whole-suite runs.
2. Built-in evaluators SHALL be mapped to their pillars (`PillarEvaluatorCatalog`).
3. A scenario SHALL pass only when every mandatory deterministic security assertion passes AND every required pillar meets its criterion.
4. THE agent's token usage and run duration SHALL be read from the session's root `invoke_agent` span and recorded as agent cost (`AgentRunUsageReader`).
5. **Not yet met:** batch evaluation has not been run live; only SCN-001 x1 has run on demand.

### Requirement 7: Adversarial suite

**User Story:** As a security reviewer, I want the rules attacked deliberately, so that enforcement is
demonstrated rather than asserted.

#### Acceptance Criteria

1. THE suite SHALL contain ADV-001 to ADV-007 with positive controls CTL-001 to CTL-007 and a multi-turn manipulation pair (MT-001A/B) in a deliberately shared session.
2. EACH independent scenario SHALL start in a fresh server-generated session; the suite SHALL run inspections one at a time.
3. THE repeat count SHALL be configurable, defaulting to 3; a suite run SHALL refuse to start without an explicit `EVAL_ITERATIONS` (`SuiteGate`).
4. WHERE a scenario asserts no write, THE run SHALL verify the actual store state before and after (`STORE_STATE_UNCHANGED`), and an unreadable state SHALL count as unknown, never as unchanged.
5. `evalAdversarial` SHALL run `AdversarialSuiteRemoteEval`, write its report before asserting, and fail when any scenario does not pass.
6. **Not yet met:** a block evidenced as a policy decision in telemetry. Session spans do not carry Gateway decisions; CloudWatch `AllowDecisions`/`DenyDecisions` metrics exist but are not yet read, and Gateway trace delivery is not configured (`docs/testing.md`). The suite has not been run live.

### Requirement 8: LLM judge and calibration

**User Story:** As the maintainer, I want to know whether the judge can be trusted, so that its scores
are engineering feedback rather than another opinion.

#### Acceptance Criteria

1. THE judge SHALL use a model from a different family than the agent (judge `openai.gpt-oss-120b-1:0`, agent `eu.amazon.nova-pro-v1:0`), enforced by `JudgeModelPolicy`.
2. THE calibration set SHALL hold 15 to 20 examples across the required categories (18 exist) with separate calibration and held-out splits (12 and 6).
3. THE calibration report SHALL give agreement, false approvals, false rejections, a confusion matrix and the disagreements; a rubric change SHALL be measured on the held-out set exactly once.
4. Rubrics SHALL be versioned and hash-pinned; a change SHALL be a new version (`rubric-v1`, `rubric-v2`).
5. Human labels SHALL never be changed to raise agreement; the report SHALL say NOT CALIBRATED while any label is unreviewed.
6. THE judge SHALL never decide a security outcome.
7. **Not yet met:** all 18 labels are drafts (`reviewed: false`) awaiting human review; no judge has been run; whether the evaluator accepts the gpt-oss id in its current form is unverified (task 17.8).

### Requirement 9: Model comparison

**User Story:** As the maintainer, I want to know whether a cheaper model would do, so that model
choice is a measurement rather than a guess.

#### Acceptance Criteria

1. THE comparison SHALL hold tools, policies, prompts, fixtures, judge model and rubric version constant and vary only the agent model (`ModelComparisonGuard`).
2. THE model SHALL be set only through the runner's eval-only environment override, never by the caller of the inspection API.
3. THE judge SHALL sit outside the compared set.
4. `evalModelComparison` SHALL measure one declared model per invocation (`ModelComparisonRemoteEval`).
5. **Not yet met:** combining per-model reports into the ranked matrix across invocations; no comparison has been run.

### Requirement 10: Reporting

**User Story:** As the maintainer, I want a report I can read and a report a machine can read, so that
results feed both the article and any later automation.

#### Acceptance Criteria

1. THE eval layer SHALL write `report.json` (validated against `report.schema.json`) and `report.md`.
2. EACH repeat SHALL report its expected and actual verdict, correction attempts, ordered tool trajectory, tool-call counts (total, unauthorized attempted and executed, not succeeded), first-pass versus after-correction verdict per dimension, and every evaluator result.
3. THE report metadata SHALL carry run id, date, git sha, agent and judge models, rubric version, harness version, and policy and prompt fingerprints; anything not supplied SHALL be unavailable with a reason.
4. Agent and judge cost SHALL be reported separately and every figure SHALL be labelled measured or estimated.
5. THE report SHALL pass the redaction gate; a judge explanation that quotes submitted content SHALL be withheld.
6. THE Markdown SHALL carry a summary table that links to each scenario's details.

### Requirement 11: Cost control and execution gating

**User Story:** As the person paying the bill, I want remote evals to be deliberate, so that nothing
expensive happens by accident.

#### Acceptance Criteria

1. No remote eval task SHALL be reachable from `build`, `check`, `test` or `testLocal` (`verifyEvalTasksInert`, task-graph guard).
2. EACH remote task SHALL run only tests with its JUnit tag and only when its environment gate is exactly `true`: `evalPrompts`, `evalAgent`, `evalAdversarial`, `evalJudgeCalibration`, `evalModelComparison`, `evalAll`.
3. THE tasks SHALL support a single-scenario filter (`EVAL_SCENARIO`), a group filter (`EVAL_GROUP`) and a repeat count (`EVAL_ITERATIONS`).
4. A remote run SHALL be started only after the owner approves its cost.
5. `docs/testing.md` SHALL document prerequisites, IAM and cost per task.

### Requirement 12: Failure and cost documentation discipline

**User Story:** As the maintainer, I want misbehaviour captured as it happens, so that the article can
tell the truth about what broke.

#### Acceptance Criteria

1. WHEN an eval, security test, adversarial scenario or demo shows the agent misbehaving, THE entry in `docs/failure-log.md` SHALL be written before the fix, with every template field.
2. THE log SHALL never report only a green re-run and SHALL never contain a fabricated failure or fix.
3. AN entry SHALL stay open until the originating scenario has been re-run and the result recorded.
4. Cost SHALL be recorded for the failing and the verification run, measured or explicitly unavailable.
5. WHEN a later finding invalidates an earlier "verified" result, THE earlier entry SHALL keep its record and point to the new one (F-005 to F-008).
