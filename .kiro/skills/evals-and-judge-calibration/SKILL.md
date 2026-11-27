---
name: evals-and-judge-calibration
description: How to test the AgentCore Managed Harness agent and its review/repair engine — the six evaluation pillars, deterministic path and configuration-contract tests, prompt/full-flow evals, adversarial scenarios, LLM-judge calibration, and the mandatory failure/cost documentation discipline. Activate when writing tests or evals, changing prompts, policies, the model, or the tool surface.
---

# Evals & Judge Calibration

Use this when writing tests or evals, or when changing a prompt, a policy, the model, or the tool
surface. Full detail: `.kiro/steering/testing-and-evals.md` and `docs/testing.md`. Approach adapted
from ["Testing Production AI Applications on AWS"](https://builder.aws.com/content/3KfiN7tGSyq1cAznvcG1d8Hhg3t/testing-production-ai-applications-on-aws).

The agent runs on the **Amazon Bedrock AgentCore Managed Harness**. There is no Koog, no Dokimos, and
no custom agent loop. **AgentCore Evaluations is the eval engine**; Kotlin/JUnit is only a thin
submit-and-assert layer.

## The six pillars — the reporting spine

P1 task completion · P2 tool selection & arguments · P3 agent trajectory · P4 efficiency ·
P5 output correctness · P6 model comparison.

**Policy compliance is reported separately from all six.** A scenario passes only when every
mandatory deterministic security assertion passes *and* the pillar criteria are met.

## Three layers

1. **Bottom — local, deterministic, free (no model, no AWS).**
   - Deterministic checks first, in code: question format invariants (MC = 1 correct, MR = 2+), unique
     option ids, non-empty stem, `ApplicableDimensions` matches the `ExamContext`, and the
     `Assessment` evidence-basis/confidence invariant.
   - **Path tests, not topology tests.** The managed loop is AWS's — no node/edge model, no
     `assertEdges` equivalent. **Never write fake topology tests.** Test the decisions the application
     owns: repair decision, retry budget boundaries, revalidation gate, evidence
     ledger, review scope, final verdict.
   - **Configuration-contract tests** on the declared tool surface: `allowedTools` holds no `shell`,
     `read`/`write`/`edit`, `file_*`, `@builtin`, `subagent`, `web_fetch` or `*`; execution limits set
     explicitly; policy engine in `ENFORCE`; nothing grants
     `bedrock-agentcore:InvokeAgentRuntimeCommand`; no wildcard IAM; tool schemas match their DTOs.
   - Focused prompt eval: exercise one prompt **we own** against a real model.
2. **Middle — full-flow evals against the deployed harness (real model).** AgentCore Evaluations:
   on-demand for build-time scenarios, batch for suite and comparison runs, at `SESSION` / `TRACE` /
   `TOOL_CALL` level. Deterministic security assertions are **Kotlin Lambda code-based evaluators**;
   the judge handles only genuinely semantic criteria. Track latency and cost, **agent vs judge
   separately**.
3. **Top — judge calibration.** Compare the judge against human-labelled cases before trusting its
   scores; refine instructions on disagreement (watch **false passes**); keep calibration and held-out
   splits separate; re-run after any judge/model/rubric/prompt change; grow the set with each new
   failure mode.

## Hard rules

- Remote evals call real Bedrock and AgentCore → they cost money. Tag them, gate them behind an env
  var, run them via a dedicated Gradle task, and **ask the user before running** them.
- Unit, path and contract tests run on every build with no model cost; keep Bedrock out of them.
- Use a different model for the judge than the agent. For P6 the judge must sit **outside** the
  compared model set, or self-preference bias contaminates the comparison.
- Record only **measured** numbers — never invent latency or cost figures. Label estimates as
  estimates; report an unavailable metric as unavailable.
- Evals must verify the engine labels judgments honestly (evidence basis), not just that it answers.
- **Never claim coverage of the harness's internal prompts** — they are not reachable. Say "indirect".

## When the agent misbehaves — document first, then fix

An eval, security test or adversarial scenario that shows misbehaviour is **documented immediately,
before the fix**, as an entry in `docs/failure-log.md`: date, run ID, scenario and repeat; the rule or
pillar violated; the exact triggering input and the **actual** response and tool calls; root cause;
the fix and which layer it landed in (prefer deterministic over prompt); the post-fix re-run evidence
with its run ID; and the measured cost of both runs. Then update the living article's "rules that
broke and how they were fixed" section.

Never re-run until green and report only the green run. Never fabricate a failure or a fix. A fixed
failure stays in the log as history.
