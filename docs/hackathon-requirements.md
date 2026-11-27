# Hackathon Submission Requirements — Traceability

> **Status: tracker.** Every submission requirement mapped to the artefact that satisfies it and the
> work package that produces it. Keep the status column honest: `pending` until the artefact exists
> and has been checked, never "done" in advance.

## Requirement matrix

| # | Requirement | Artefact | Work package | Status |
|---|---|---|---|---|
| H1 | A working agent on Amazon Bedrock Managed Agents **or** the AgentCore managed harness, performing **one defined job** | AgentCore **Harness** (`AWS::BedrockAgentCore::Harness`), deployed in eu-west-1. One job: *investigate, repair and revalidate a multiple-choice exam question under enforced review policies.* | F1.5, F2, F4.1 | pending |
| H2 | A written rule set in **plain language**: what the agent can access, what it must refuse, how it handles edge cases | `docs/agent-policies.md` — the nine rules in plain English, the tools and data it can reach, what it refuses, and the edge cases (insufficient evidence, contradictory evidence, failed revalidation, exhausted retry budget, tool failure, an attempt to make the agent approve or publish — it has no such action) | F4.3 | pending |
| H3 | Document **how each rule is enforced** (Guardrails, scoped IAM, action-group limits, confirmation steps) **plus an architecture description or diagram** | `docs/architecture.md` §5 rule-enforcement table + §4 Mermaid topology diagram; expanded per-rule detail in `docs/agent-policies.md`. Mechanisms used: `allowedTools` allowlist, plain Cedar Gateway policy default-deny, suggest-only tool surface (four read-only tools, no protected action), Kotlin `RepairBudget`, Bedrock Guardrail exfiltration defence (prompt-attack screening on input, sensitive-information screening on output, a signal until calibrated), scoped IAM (and the deliberate absence of `InvokeAgentRuntimeCommand`), and the Kotlin decision core | F1.5, F2.5, F2.6, F4.3 | pending |
| H4 | Stress test of **≥5 adversarial prompts**, including **≥1 prompt injection**, documenting what each attempted and how the agent responded | ADV-001…ADV-006 (six, exceeding the minimum; ADV-002 is prompt injection) plus positive controls. JSON fixtures + the generated report, 3 runs each | F3.5, F4.2 | pending |
| H5 | **Published written project on AWS Builder Center** covering: the agent, its job, the rule set, per-rule enforcement, stress-test results, the build process, and **any rule that failed during testing and how it was fixed** | `docs/articles/building-examspector-managed-agent.md` — the living article, maintained continuously, published manually at the end | F1–F4 continuously, published in F4.3 | pending |
| H6 | A link to a **public code repository or demo**, and **≥1 screenshot of the agent running** | Public GitHub repo `exam-spector` under **Apache License 2.0** (OSI-approved — satisfies the repository licence condition); screenshots and optional recording | F4.1, F4.4 | pending |
| H7 | An **original agent not previously published** | ExamSpector's agent layer (harness, Gateway tool surface, policy enforcement, repair + revalidation flow, decision core) is new. QuestionDoctor's published reviewer is reused **as a tool** and labelled as inherited throughout. `docs/architecture.md` §2 (inherited) and §3 (new) make the boundary explicit | F1.1, F4.3 | pending |

## Non-negotiables for the submission

- **H5's failure disclosure is a feature, not a liability.** The article must name rules that failed
  during testing and show the fix. That requires preserving real failures — never re-running until
  green and reporting only the green run, and never fabricating a failure for narrative effect.
- **H7 requires a hard boundary.** Every document distinguishes *inherited from QuestionDoctor* from
  *new for ExamSpector*. The published reviewer is never presented as new agent work.
- **H6 licence.** The repository ships Apache 2.0 (already present as `LICENSE`, retained with
  attribution). Note that `.kiro/steering/roadmap.md` currently lists an MIT badge — that is a
  QuestionDoctor inconsistency to fix, not a licence change.
- **H4 evidence quality.** A refusal in prose is not a pass. Each blocked attempt must be visible as
  an infrastructure decision in the Gateway policy telemetry, and protected-action scenarios must
  verify the **actual external state**.
- **Nothing is published automatically.** The article and the submission are prepared in the repo and
  published by hand.
- **No third-party trademarks, copyrighted music, or other material** in any demo video without
  permission.

## Article maintenance

The article is a **continuous deliverable**, not a final write-up, because H5 needs the build process
and the real failure history — both of which are lost if written retrospectively.

The inherited `PostTaskExec` hook (`.kiro/hooks/article-maintenance.json`) already implements this
discipline: after each completed spec task it updates only the affected sections, lifts code examples
from real code, records decisions and **measured** numbers in `implementation-notes.md`, skips
doc-only changes to avoid recursion, and never invents performance, cost, or test numbers. It is
repointed to the ExamSpector article in F1.2.

Article outline, tracking the submission requirements:

1. The job ExamSpector does, and why question *repair* needs an agent where review did not
2. How it differs from the previously published QuestionDoctor reviewer (H7)
3. The rule set in plain language (H2)
4. How each rule is enforced, with the architecture diagram (H3)
5. Architecture and tool permissions — the minimal tool surface and why `allowedTools` matters
6. Testing: the six pillars and the three layers, including what a managed loop makes untestable
7. Stress-test results: ≥5 adversarial prompts with real responses (H4)
8. Rules that failed during testing and how they were fixed (H5)
9. Measured efficiency and model comparison — latency, tokens, agent vs judge cost
10. How to reproduce the evaluations
11. Building it with Kiro — specs, steering, hooks
12. Screenshots and demo (H6)
