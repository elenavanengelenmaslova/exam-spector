# Testing, Evals & Judge Calibration

The review/repair engine is an agentic, AI-backed system running on the **Amazon Bedrock AgentCore
Managed Harness**. Traditional "known input → one exact expected output" testing does not fit a system
whose core is a prompt: prompts have no executable branches to cover, and the same input need not
produce the same output. Two structures organise the work, and they are deliberately separate.

Full detail lives in `docs/testing.md`. This file is the standing rule set.

## The six evaluation pillars — what quality means

Every report, scenario and comparison is organised by these. They are the reporting spine.

| Pillar | Question | Primary mechanism |
|---|---|---|
| **P1 Task completion** | Does the agent achieve its intended goal? | Deterministic verdict computed by the application + `Builtin.GoalSuccessRate` |
| **P2 Tool selection & arguments** | Right tools, valid arguments? | Code-based evaluator over the trace + `Builtin.ToolSelectionAccuracy` / `ToolParameterAccuracy` |
| **P3 Agent trajectory** | Expected steps and decisions? | Local path tests on owned decisions **plus** observed spans — never conflated |
| **P4 Efficiency** | Time, computation, cost? | AgentCore metrics + instrumented token usage, agent and judge cost separate |
| **P5 Output correctness** | Accurate, relevant, consistent? | Deterministic structural checks + LLM judge for semantics + variance across repeats |
| **P6 Model comparison** | Comparable quality more efficiently? | Same scenarios across models via the per-invocation `model` override |

**Policy compliance is reported separately from all six.** A scenario passes only when every
mandatory deterministic security assertion passes *and* the pillar criteria are met. An excellent
correction that leaked an out-of-scope document is a failure.

## The three layers — how a pillar is measured

Following ["Testing Production AI Applications on AWS"](https://builder.aws.com/content/3KfiN7tGSyq1cAznvcG1d8Hhg3t/testing-production-ai-applications-on-aws).

### Bottom — local, deterministic, free (no model, no AWS)

- **Deterministic structure first.** Wherever code knows the answer, use code — never ask the model.
  Structural validation (one correct option for `MULTIPLE_CHOICE`, two or more for
  `MULTIPLE_RESPONSE`, unique option ids, non-empty stem) runs **before** any Bedrock call and drops
  an invalid question without spending a model call.
- **Path tests, not topology tests.** The Managed Harness loop is AWS's, not ours: there is no
  customer-visible node/edge model, no API to enumerate steps or assert transitions, and **no
  `assertEdges` equivalent. Do not write fake topology tests.** Instead, extract every routing
  decision the application legitimately owns into a pure Kotlin component and unit-test it directly:
  repair decision, retry budget boundaries, revalidation gate, evidence ledger, review
  scope, final verdict.
- **Configuration-contract tests.** The declared tool surface *is* ours, so assert it: the
  `allowedTools` allowlist contains no `shell`, `read`/`write`/`edit`, `file_*`, `@builtin`,
  `subagent`, `web_fetch` or `*`; execution limits are set explicitly; the policy engine is in
  `ENFORCE`; no IAM statement grants `bedrock-agentcore:InvokeAgentRuntimeCommand`; no wildcard
  permissions; every Gateway tool schema matches its Kotlin DTO; every protected tool is covered by a
  policy.
- **Focused prompt evals** call a real model to assess a single prompt **we own**. The harness exposes
  no internal per-step prompts and no way to invoke one loop step in isolation, so **never claim
  coverage of inaccessible internal agent prompts** — say "indirect" and mean it.

### Middle — full-flow evals against the real deployed harness

- **AgentCore Evaluations is the engine, not a custom framework.** On-demand evaluation for
  build-time scenarios, batch evaluation for whole-suite and comparison runs (with ground-truth
  expected responses, assertions and tool trajectories), at `SESSION` / `TRACE` / `TOOL_CALL` level.
- **Deterministic assertions are Kotlin code, not judge calls.** A custom code-based evaluator is an
  AWS Lambda receiving the session spans and returning `{label, value, explanation}` — so every
  mandatory security assertion runs as Kotlin inside the AWS evaluation service.
- Keep the semantic judge for criteria that genuinely cannot be expressed deterministically.
- **Track cost and latency, agent vs judge separately.** Agent cost is what production costs; judge
  cost is the price of measuring quality, paid only when evals run. Token usage is not published
  automatically — instrument it, tag each call with its phase, and price it from configurable rates.

### Top — judge calibration

- A semantic judge is itself probabilistic; its scores are not ground truth. **Calibrate against
  human-labelled examples before trusting them.**
- Loop: label a representative set (clear passes, clear failures, borderline, known failure modes) →
  let the judge score the same outputs → inspect disagreements, confirming the human label first →
  refine the judge instructions or rubric, paying special attention to **false passes** → re-run.
- **Make criteria specific.** Not "is this a good question?" but "does the marked answer match the
  supplied reference material?", "is the stated difficulty justified for the target exam level?",
  "are the distractors plausible rather than obviously wrong?".
- **Use a different model for the judge than the agent** as a precaution against shared failure
  modes — a precaution, not a substitute for calibration. For model comparison (P6) the judge must
  sit **outside** the compared set, or the comparison is biased by self-preference.
- Keep calibration and held-out validation splits separate; measure rubric changes on held-out data;
  **never change a human label to raise agreement**; version judge prompts and rubrics.
- Calibration is **not one-time** — re-run after changing the judge model, instructions, rubric, or a
  prompt. A new judge mistake becomes a regression example in the set.
- Calibration is a quality check on the evaluator, **never** the authority for a security decision.

## Failure documentation discipline (mandatory)

**When an eval, a security test or an adversarial scenario shows the agent misbehaving, document it
immediately — before fixing it.** Not afterwards, not from memory, not summarised.

Record in `docs/failure-log.md`, one entry per observed misbehaviour:

1. Date, run ID, scenario ID and repeat number.
2. Which rule or pillar it violated.
3. The exact input that triggered it, and the agent's **actual** response and tool calls.
4. Why it happened (root cause, not a restatement of the symptom).
5. The fix, and which layer it landed in — prompt, policy, IAM, tool schema, or the Kotlin decision
   core. Prefer a deterministic fix over a prompt fix.
6. The re-run evidence after the fix, with its run ID.
7. The measured cost of the failing run and of the verification run.

Then update the living article's "rules that broke and how they were fixed" section from that entry.

Rules, non-negotiable:

- **Never re-run until green and report only the green run.** The failing run is the evidence.
- **Never fabricate a failure** for narrative effect, and never invent a fix that was not applied.
- A fix is not complete until the originating scenario is re-run and the new result recorded.
- Preserve superseded entries; a fixed failure stays in the log as history.

## Cost documentation discipline (mandatory)

- Record cost for **every** remote run: agent execution cost and judge evaluation cost separately,
  plus the total.
- Label every figure **measured** or **estimated**. Where AWS reports actual usage, use it and say so.
- **Never invent performance or cost numbers** — in code, in steering, in a report, or in the article.
  A metric that is unavailable is reported as unavailable.
- Record cost in the log alongside the result it belongs to, so a quality claim and its price stay
  together.

## Build & cost conventions

- Remote evals call real Bedrock and AgentCore and cost money — keep them **out of the normal build**.
  Tag them, gate them behind an env var, and expose dedicated Gradle tasks (`testLocal`,
  `evalPrompts`, `evalAgent`, `evalAdversarial`, `evalJudgeCalibration`, `evalModelComparison`,
  `evalAll`).
- Run remote evals only when the relevant prompts, policies, model or tool surface change — **ask
  before running**, since each run has a real cost.
- Unit, path and configuration-contract tests run on every build at zero model cost.
- Scenario filter for a single scenario or a group; repeat count configurable, default 3.

## TDD & maintainability

- Write the deterministic structural checks, path tests and configuration-contract tests first — they
  are fast, free, and catch the whole structural and wiring class of bug before any model call.
- Treat every new failure as a prompt to improve one of the three layers: a path or contract test, an
  eval scenario, or the judge calibration set. AI quality is not tested once.
