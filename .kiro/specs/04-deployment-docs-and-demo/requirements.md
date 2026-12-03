# Requirements Document

> **PLACEHOLDER.** Introduction and requirement headings are real; EARS acceptance criteria are not
> written yet. Depends on Features 1–3. **Every task in this feature needs explicit approval** — it
> creates billable AWS resources and runs paid evaluation batches.

## Introduction

Feature 4 of four. It deploys the stack, verifies that enforcement is real rather than designed, and
produces the documentation and demonstration material — including the submission artefacts tracked in
`docs/hackathon-requirements.md`.

This is where claims become evidence. Up to this point `docs/agent-policies.md` says how each rule is
enforced; here each of those claims is either confirmed against the live agent, or it fails and
becomes an entry in `docs/failure-log.md` and a section of the article.

## Requirements

### Requirement 1: Deploy ExamSpector without touching the earlier review service

**User Story:** As an operator, I want a safe first deploy, so that the earlier review service's stack
is unaffected.

#### Acceptance Criteria

_TBD. Must cover: an adapted `deploy.sh`; `sam validate --lint` exiting 0; explicit user approval
before the first deploy; verification that no resource name collides with the earlier service's resource names; and the
deployed stack reaching a usable state._

### Requirement 2: Verify enforcement against the live agent

**User Story:** As a security reviewer, I want each rule tested against reality, so that the
enforcement map is evidence rather than intent.

#### Acceptance Criteria

_TBD. Must cover: running the adversarial suite against the live stack; every expected block appearing
as a policy decision in Gateway telemetry rather than only a verbal refusal; no-write
scenarios verified against actual store state; and any rule that fails being logged and fixed
rather than quietly re-run._

### Requirement 3: Calibrate and promote the guardrail policy

**User Story:** As an operator, I want the injection threshold chosen from data, so that it blocks
attacks without blocking legitimate reviews.

#### Acceptance Criteria

_TBD. Must cover: collecting the `ConfidenceScore` distribution with the policy in `LOG_ONLY`;
checking `LogOnlyDecisionFlips` before promotion; promoting to `ACTIVE`; and recording the chosen
threshold with the data behind it._

### Requirement 4: Produce the documentation set

**User Story:** As a reader, I want documentation that matches the implementation, so that nothing
describes a system that does not exist.

#### Acceptance Criteria

_TBD. Must cover: `architecture.md` and `testing.md` reconciled with the implementation;
`agent-policies.md` confirmed; `evaluations.md` written from real results; the article `docs/articles/building-examspector-managed-agent.md`
written (replaces `hackathon-submission.md`); and every row of `hackathon-requirements.md` closed against a real artefact._

### Requirement 5: Complete the living article

**User Story:** As the author, I want a publishable write-up, so that the submission can be made.

#### Acceptance Criteria

_TBD. Must cover: the agent's job; how it differs from the published reviewer; the rule
set; per-rule enforcement with the architecture diagram; at least five real adversarial results
including prompt injection; rules that broke and how they were fixed; measured efficiency and model
comparison; reproduction instructions; screenshots; and **no automatic publication**._

### Requirement 6: Demonstration material and publication

**User Story:** As a reviewer of the submission, I want to see the agent running, so that the claims
are visible.

#### Acceptance Criteria

_TBD — depends on D9. Must cover: at least one screenshot of the agent running; an optional recording
free of third-party trademarks and copyrighted material; the repository public under Apache 2.0; and a
pre-publication pass for account-specific values and secrets._
