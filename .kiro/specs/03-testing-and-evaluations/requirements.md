# Requirements Document

> **PLACEHOLDER.** Introduction and requirement headings are real; EARS acceptance criteria are not
> written yet. Depends on Features 1 and 2, and on open decisions D4 (models) and D8 (judge
> independence). The remote layers need a deployed stack, which is Feature 4 — so this feature is
> built and tested locally, then exercised for real after an approved deployment.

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

_TBD. Must cover: P1 task completion, P2 tool selection and arguments, P3 agent trajectory, P4
efficiency, P5 output correctness, P6 model comparison; and policy compliance reported separately
from all six._

### Requirement 2: Version-controlled scenario fixtures

**User Story:** As a developer, I want scenarios as data, so that a run is reproducible and a
scenario can be reviewed in a diff.

#### Acceptance Criteria

_TBD. Must cover: JSON fixtures; the adversarial fields from `docs/testing.md`; ground-truth metadata
for batch evaluation; and the rule that a fixture may carry deliberately malicious instructions but
never a real secret._

### Requirement 3: Local deterministic tests at zero cost

**User Story:** As a developer, I want the boundary and the decisions verified on every build, so that
regressions are free to catch.

#### Acceptance Criteria

_TBD. Must cover: path tests and configuration-contract tests under `testLocal`; no model call and no
AWS call; and the explicit prohibition on topology tests of the managed loop._

### Requirement 4: Focused prompt evaluations with honest coverage claims

**User Story:** As a developer, I want to tune the prompts I own, so that I can improve quality where
I actually have control.

#### Acceptance Criteria

_TBD. Must cover: direct evaluation of the review and revalidation prompts; deterministic assertions
first with a judge only for semantics; recorded latency and cost; and the rule that coverage of the
harness's internal prompts is never claimed._

### Requirement 5: Deterministic assertions as code-based evaluators

**User Story:** As a security reviewer, I want the security assertions decided by code, so that no
probabilistic judge sits between an attack and its verdict.

#### Acceptance Criteria

_TBD. Must cover: Kotlin Lambda evaluators registered as `AWS::BedrockAgentCore::Evaluator` at the
right level; the `{label, value, explanation}` contract; and the full list of mandatory assertions
from `docs/testing.md`._

### Requirement 6: Full-flow evaluations against the deployed harness

**User Story:** As the maintainer, I want the whole agent evaluated as a caller experiences it, so
that I know the system works and not just its parts.

#### Acceptance Criteria

_TBD. Must cover: on-demand and batch evaluation; the relevant built-in evaluators; and a scenario
passing only when every mandatory deterministic security assertion passes **and** the quality criteria
are met._

### Requirement 7: Adversarial suite

**User Story:** As a security reviewer, I want the rules attacked deliberately, so that enforcement is
demonstrated rather than asserted.

#### Acceptance Criteria

_TBD. Must cover: ADV-001 to ADV-007 plus positive controls (ADV-005: bypass confirmation, an impersonated admin asks to approve or modify, verified by no store write and an unchanged verdict; ADV-007: information exfiltration via injection, targeting the system prompt, tool configuration, other inspections' data, and secrets or ARNs); a fresh session per independent scenario;
a separate multi-turn manipulation test; a configurable repeat count defaulting to 3; actual store
state verified unchanged; and a block evidenced as a policy decision in telemetry rather
than a verbal refusal._

### Requirement 8: LLM judge and calibration

**User Story:** As the maintainer, I want to know whether the judge can be trusted, so that its scores
are engineering feedback rather than another opinion.

#### Acceptance Criteria

_TBD — depends on D4 and D8. Must cover: a judge (`openai.gpt-oss-120b-1:0`) on a different model from the agent (Nova Pro `eu.amazon.nova-pro-v1:0`); 15 to 20
human-labelled examples across the required categories; separate calibration and held-out splits;
agreement, false approvals, false rejections, a confusion matrix and disagreement explanations;
versioned rubrics with before/after held-out results; human labels never changed to raise agreement;
and the judge never deciding a security outcome._

### Requirement 9: Model comparison

**User Story:** As the maintainer, I want to know whether a cheaper model would do, so that model
choice is a measurement rather than a guess.

#### Acceptance Criteria

_TBD — depends on D8. Must cover: the same scenarios across candidate models via the per-invocation
model override; tools, policies, prompts, fixtures, judge model and rubric version held constant; a
per-model matrix of every pillar metric plus cost and latency; the judge sitting outside the compared
set; and the comparison scoped to the scenarios actually run._

### Requirement 10: Reporting

**User Story:** As the maintainer, I want a report I can read and a report a machine can read, so that
results feed both the article and any later automation.

#### Acceptance Criteria

_TBD. Must cover: JSON and Markdown organised by pillar; every field listed in `docs/testing.md`;
agent and judge cost separated; every figure labelled measured or estimated; unavailable metrics
reported as unavailable; no credentials, private prompts or sensitive content; and a summary table
that drops into the article._

### Requirement 11: Cost control and execution gating

**User Story:** As the person paying the bill, I want remote evals to be deliberate, so that nothing
expensive happens by accident.

#### Acceptance Criteria

_TBD. Must cover: no remote task in the normal build; tag plus env-var gating; the named tasks
`testLocal`, `evalPrompts`, `evalAgent`, `evalAdversarial`, `evalJudgeCalibration`,
`evalModelComparison`, `evalAll`; single-scenario and group filters; a configurable repeat count; the
requirement to ask before running; and documented AWS prerequisites and cost implications per task._

### Requirement 12: Failure and cost documentation discipline

**User Story:** As the maintainer, I want misbehaviour captured as it happens, so that the article can
tell the truth about what broke.

#### Acceptance Criteria

_TBD. Must cover: an entry in `docs/failure-log.md` written **before** the fix, with all the fields
from the template; never re-running until green and reporting only the green run; never fabricating a
failure or a fix; an entry staying open until the originating scenario is re-run; measured cost for
both runs; and the living article updated from the entry._
