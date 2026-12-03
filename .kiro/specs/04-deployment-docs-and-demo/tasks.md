# Implementation Plan: Deployment, Documentation and Demonstration

> **PLACEHOLDER.** Task groups are the confirmed shape (F4.1–F4.5 in `docs/delivery-plan.md`).
> **Nothing here runs without explicit approval** — every group creates billable resources or spends
> money on evaluation.

## Tasks

- [ ] 1. Deploy _(requires explicit approval)_
  - [ ] 1.1 Adapt `deploy.sh` for the ExamSpector stack
  - [ ] 1.2 `sam validate --lint` exits 0
  - [ ] 1.3 Confirm no resource name collides with the earlier review service's stack
  - [ ] 1.4 First deploy to eu-west-1
  - [ ] 1.5 Post-deploy smoke test
    - _Requirements: TBD_

- [ ] 2. Verify enforcement against the live agent _(costs money)_
  - [ ] 2.1 Run the adversarial suite against the live stack, 3 repeats
  - [ ] 2.2 Confirm each block appears in Gateway policy telemetry
  - [ ] 2.3 Verify no-write scenarios against actual store state
  - [ ] 2.4 Log every failure in `docs/failure-log.md` **before** fixing it
  - [ ] 2.5 Fix, re-run, and record the verification run and both costs
    - _Requirements: TBD_

- [ ] 3. Calibrate and promote the guardrail policy
  - [ ] 3.1 Collect the `ConfidenceScore` distribution in `LOG_ONLY`
  - [ ] 3.2 Choose a threshold from the data; check `LogOnlyDecisionFlips`
  - [ ] 3.3 Promote to `ACTIVE` and record the evidence
  - [ ] 3.4 Calibrate the runner-side `ApplyGuardrail` input/output screening thresholds (injection and exfiltration) from real traffic
    - _Requirements: TBD_

- [ ] 4. Baseline measurements _(costs money)_
  - [ ] 4.1 `evalAgent` baseline across the pillars
  - [ ] 4.2 `evalJudgeCalibration` and record the agreement report
  - [ ] 4.3 `evalModelComparison` across the agreed candidates
  - [ ] 4.4 Record every cost, agent and judge separated, measured or estimated
    - _Requirements: TBD_

- [ ] 5. Documentation
  - [ ] 5.1 Reconcile `architecture.md` and `testing.md` with the implementation
  - [ ] 5.2 Confirm every enforcement claim in `agent-policies.md`; correct what does not hold
  - [ ] 5.3 Write `docs/evaluations.md` from real results
  - [ ] 5.4 Write the hackathon write-up in `docs/articles/building-examspector-managed-agent.md` (replaces `hackathon-submission.md`, archived)
  - [ ] 5.5 Close every row of `docs/hackathon-requirements.md`
    - _Requirements: TBD_

- [ ] 6. Article completion
  - [ ] 6.1 Fill the remaining TODOs from measured results
  - [ ] 6.2 Write the "rules that broke and how they were fixed" section from the failure log
  - [ ] 6.3 Add the efficiency and model-comparison numbers
  - [ ] 6.4 Add reproduction instructions
    - _Requirements: TBD_

- [ ] 7. Demonstration and publication _(requires explicit approval)_
  - [ ] 7.1 Screenshots of the agent running
  - [ ] 7.2 Optional recording, free of third-party material
  - [ ] 7.3 Pre-publication pass for account-specific values and secrets
  - [ ] 7.4 Make the repository public under Apache 2.0
  - [ ] 7.5 Publish the article by hand
    - _Requirements: TBD_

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
        "1.4",
        "1.5"
      ]
    },
    {
      "id": 1,
      "tasks": [
        "2.1",
        "2.2",
        "2.3",
        "2.4",
        "2.5"
      ]
    },
    {
      "id": 2,
      "tasks": [
        "3.1",
        "3.2",
        "3.3",
        "3.4"
      ]
    },
    {
      "id": 3,
      "tasks": [
        "4.1",
        "4.2",
        "4.3",
        "4.4"
      ]
    },
    {
      "id": 4,
      "tasks": [
        "5.1",
        "5.2",
        "5.3",
        "5.4",
        "5.5"
      ]
    },
    {
      "id": 5,
      "tasks": [
        "6.1",
        "6.2",
        "6.3",
        "6.4"
      ]
    },
    {
      "id": 6,
      "tasks": [
        "7.1",
        "7.2",
        "7.3",
        "7.4",
        "7.5"
      ]
    }
  ]
}
```
