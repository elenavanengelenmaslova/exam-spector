---
name: evals-and-judge-calibration
description: How to test QuestionDoctor's AI review engine — deterministic structure tests, topology tests, outcome/prompt evals, and LLM-judge calibration. Activate when writing tests or evals for the review engine or changing prompts/model.
---

# Evals & Judge Calibration (QuestionDoctor)

Use this when writing tests or evals for the review engine, or when changing a review prompt, the
model, or the (Stage 2+) strategy graph. Full detail: `.kiro/steering/testing-and-evals.md`. Approach
adapted from ["Testing Production AI Applications on AWS"](https://builder.aws.com/content/3KfiN7tGSyq1cAznvcG1d8Hhg3t/testing-production-ai-applications-on-aws).

## Three layers

1. **Bottom — structure/graph tests + focused prompt evals (cheap).**
   - Deterministic checks first, in code, no model call: question format invariants (MC = 1 correct,
     MR = 2+), unique option ids, non-empty stem, `ApplicableDimensions` matches the `ExamContext`,
     and the `Assessment` evidence-basis/confidence invariant.
   - Topology tests (Stage 2+, Koog graph): assert nodes, reachability, and edge/retry conditions
     without running node bodies or a model.
   - Focused prompt eval: exercise one dimension's prompt against a real model.
2. **Middle — outcome evals (real model).** Run the full review for a scenario; combine deterministic
   checks (report shape, valid verdicts, honesty invariant) with a semantic LLM judge (is the factual
   verdict right, is the difficulty judgment reasonable). Track latency and cost, REVIEW vs. JUDGE
   separately via a test-only token-capturing Bedrock client decorator.
3. **Top — judge calibration.** Compare the LLM judge against human-labelled cases before trusting its
   scores; refine judge instructions on disagreement (watch false passes); re-run after any judge/model/
   prompt change; grow the calibration set with each new failure mode.

## Hard rules
- Evals call real Bedrock → cost money. Tag `@Tag("bedrock-eval")`, gate behind `BEDROCK_EVAL_ENABLED`,
  run via a dedicated Gradle task, and **ask the user before running** them.
- Unit/structure tests run on every build with no model cost; keep Bedrock out of them (mock the port).
- Use a different model for the judge than for review.
- Record only **measured** numbers — never invent latency or cost figures.
- Evals must verify the engine labels judgments honestly (evidence basis), not just that it answers.
