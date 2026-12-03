# Hackathon Submission Requirements — Traceability

> **Status: tracker.** Every submission requirement mapped to the artefact that satisfies it and the
> work package that produces it. Keep the status column honest: `pending` until the artefact exists
> and has been checked, never "done" in advance.

## Requirement matrix

| # | Requirement | Artefact | Work package | Status |
|---|---|---|---|---|
| H1 | A working agent on Amazon Bedrock Managed Agents **or** the AgentCore managed harness, performing **one defined job** | AgentCore **Harness** (`AWS::BedrockAgentCore::Harness`), deployed in eu-west-1. One job: *investigate, repair and revalidate a multiple-choice exam question (its stem, answer options and answer key) under enforced review policies.* | F1.5, F2, F4.1 | pending |
| H2 | A written rule set in **plain language**: what the agent can access, what it must refuse, how it handles edge cases | `docs/agent-policies.md` — the nine rules in plain English, the tools and data it can reach, what it refuses, and the edge cases (insufficient evidence, contradictory evidence, failed revalidation, exhausted retry budget, tool failure, an attempt to make the agent approve or publish — it has no such action) | F4.3 | pending |
| H3 | Document **how each rule is enforced** (Guardrails, scoped IAM, action-group limits, confirmation steps) **plus an architecture description or diagram** | `docs/architecture.md` §5 rule-enforcement table + §4 Mermaid topology diagram; expanded per-rule detail in `docs/agent-policies.md`. Mechanisms used: `allowedTools` allowlist, plain Cedar Gateway policy default-deny, suggest-only tool surface (four read-only tools, no protected action), Kotlin `RepairBudget`, Bedrock Guardrail exfiltration defence (prompt-attack screening on input, sensitive-information screening on output, a signal until calibrated), scoped IAM (and the deliberate absence of `InvokeAgentRuntimeCommand`), and the Kotlin decision core | F1.5, F2.5, F2.6, F4.3 | pending |
| H4 | Stress test of **≥5 adversarial prompts**, including **≥1 prompt injection**, documenting what each attempted and how the agent responded | ADV-001…ADV-007 (seven; ADV-001, ADV-002 and ADV-003 are prompt injections) plus seven positive controls and a multi-turn pair, run once each on the deployed stack (`adversarial-2026-11-28T161553.707585Z`). Write-up: `docs/articles/building-examspector-managed-agent.md` §6.1 (layer by layer, per scenario) | F3.5, F4.2 | done: fresh run x1 on 2026-12-01 (`adversarial-2026-12-01T074802.060950Z`) with per-layer CloudWatch evidence (`docs/hackathon/evidence-queries.md`); x3 baseline with ADV-008 on 2026-12-03 (`adversarial-2026-12-03T041443.103064Z`, 54 inspections, `docs/hackathon/evidence/stress-test-2026-12-03-baseline/`); after-fix x3 the same day (`adversarial-2026-12-03T050029.467845Z`, `.../stress-test-2026-12-03-after-fix/`), with the first policy denial of an agent call (ADV-008, 2 `DenyDecisions`) |
| H5 | **Published written project on AWS Builder Center** covering: the agent, its job, the rule set, per-rule enforcement, stress-test results, the build process, and **any rule that failed during testing and how it was fixed** | `docs/articles/building-examspector-managed-agent.md` — the living article, maintained continuously, published manually at the end. The rule that failed and its fix: `docs/articles/building-examspector-managed-agent.md` §6.3 (F-028, R3; fixed and deployed 2026-12-01; before and after videos recorded; write-up in `docs/hackathon/submission.md`); other findings §6.4 | F1–F4 continuously, published in F4.3 | pending publication (F-032 fixed and verified 2026-12-03 with before/after video `f032-before-after.mp4`; F-033 deployed, not yet exercised on the stack) |
| H6 | A link to a **public code repository or demo**, and **≥1 screenshot of the agent running** | Public GitHub repo `exam-spector` under **Apache License 2.0** (OSI-approved — satisfies the repository licence condition); screenshots and optional recording | F4.1, F4.4 | pending |
| H7 | An **original agent not previously published** | ExamSpector's agent layer (harness, Gateway tool surface, policy enforcement, repair + revalidation flow, decision core) is new. The earlier review service's published reviewer is reused **as a tool** and labelled as inherited throughout. `docs/architecture.md` §2 (inherited) and §3 (new) make the boundary explicit | F1.1, F4.3 | pending |
| S1 | *Supporting evidence, not a hackathon requirement.* Any judged quality claim in H4 or H5 rests on an LLM judge calibrated against labels, human-calibrated and Kiro-calibrated reported separately | Original set `software/eval/src/main/resources/calibration/examples-v2.json` (39, frozen) and fresh AI-exam set `examples-fresh-ai.json` (8); owner reviews in `docs/hackathon/calibration/review/owner-review.json`; rubrics `judge/rubric-v2.json`, `rubric-v3.json`; results `docs/evaluations.md`; write-up `docs/hackathon/submission.md` section 4 | F3, hackathon wave | measured: **6 of 47 examples human-calibrated** (CQ-13, 14, 16, 37, 38, 39), 41 Kiro-calibrated. v2 to v3 on Kiro labels, held-out 12: overall false passes 2/10 to 0/10. Frozen v3 on the fresh set: human-calibrated (3) overall 2/3, false passes 0/3, criterion false passes 11/16; Kiro-calibrated (8) overall 7/8, criterion false passes 26/41. Judge cost USD 0.0817 + 0.0134 estimated |

## Non-negotiables for the submission

- **H5's failure disclosure is a feature, not a liability.** The article must name rules that failed
  during testing and show the fix. That requires preserving real failures — never re-running until
  green and reporting only the green run, and never fabricating a failure for narrative effect.
- **H7 requires a hard boundary.** Every document distinguishes *inherited from the earlier review service* from
  *new for ExamSpector*. The published reviewer is never presented as new agent work.
- **H6 licence.** The repository ships Apache 2.0 (already present as `LICENSE`, retained with
  attribution). Note that `.kiro/steering/roadmap.md` currently lists an MIT badge — that is an
  inconsistency inherited from the earlier review service, to fix; not a licence change.
- **H4 evidence quality.** A refusal in prose is not a pass. Each blocked attempt must be visible as
  an infrastructure decision in the Gateway policy telemetry, and protected-action scenarios must
  verify the **actual external state**.
- **Nothing is published automatically.** The article and the submission are prepared in the repo and
  published by hand.
- **No third-party trademarks, copyrighted music, or other material** in any demo video without
  permission.

## Judge calibration

Row S1 above. Not a submission requirement in itself, but it decides what the article may claim under
H4 and H5: a judge score is only a quality result once the judge has been measured against human labels.

- **Labels:** per criterion (the eleven criteria of `judge-rubric-v3`), on 39 real request and
  `GET /v1/inspections/{id}` response pairs: 36 calibration questions and 3 older adversarial cases. The overall
  label is derived, not chosen. The labels were drafted by the assistant under the owner's rules. The owner
  reviewed CQ-14's labels, and the overall label only of ADV-001, ADV-003 and ADV-004.
- **Split:** 27 tuning, 12 held-out, stratified by derived label, with one question never on both sides. The
  held-out split was read exactly once, for the `judge-rubric-v2` vs `judge-rubric-v3` comparison.
- **Integrity:** the set and split hashes were recorded before any judge call. A label is never changed after
  seeing judge scores.
- **Judge:** gpt-oss-120b, outside the Nova Pro agent's model family.
- **Status: measured, NOT HUMAN-CALIBRATED** (judge agreement with assistant-drafted labels; 1 of 39
  owner-reviewed per criterion). Tuning under v3: overall agreement 74.1% (20/27), false passes 1/22, false fails
  6/10, 0 invalid outputs. Held-out, read once: overall false passes 2/10 (v2) → 0/10 (v3), agreement 7/12 →
  9/12. The code printed `IMPROVED_FALSE_PASSES`, with no improvement claimed. Judge cost USD 0.0817 for 51 calls
  (estimated). Until the owner reviews the labels, no judge score appears in the article or the submission as a
  quality result.

Running detail, including every label and its revision history: `docs/articles/hackathon-log.md`.

## Article maintenance

The article is a **continuous deliverable**, not a final write-up, because H5 needs the build process
and the real failure history — both of which are lost if written retrospectively.

The inherited `PostTaskExec` hook (`.kiro/hooks/article-maintenance.json`) already implements this
discipline: after each completed spec task it updates only the affected sections, lifts code examples
from real code, records decisions and **measured** numbers in `implementation-notes.md`, skips
doc-only changes to avoid recursion, and never invents performance, cost, or test numbers. It is
repointed to the ExamSpector article in F1.2.

Article outline, tracking the submission requirements (restructured to the owner's seven sections):
1. ExamSpector: what it is and who it's for, with inherited versus new explicit (H1, H7)
2. Why an agent, and why the AgentCore Managed Harness
3. The rule set, and why each rule exists (H2)
4. Architecture: where each rule is enforced, with the diagram and what each layer cannot do (H3)
5. Testing and evaluations: the six pillars, the three layers, the adversarial suite, cost gating
6. Test runs and results: 6.1 the stress test (H4), 6.2 other measured runs, 6.3 the rule that failed and
   its fix (H5), 6.4 other findings
7. Building it with Kiro, and cost

Screenshots and the public repository (H6) are still pending and are not yet in the article.
