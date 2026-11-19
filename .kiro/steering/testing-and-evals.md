---
inclusion: always
---

# QuestionDoctor — Testing, Evals & Judge Calibration

QuestionDoctor's review engine is an agentic, AI-backed system. Traditional "known input → one exact
expected output" testing does not fit a system whose core is a prompt: prompts have no executable
branches to cover, and the same input need not produce the same output. We therefore test in three
layers, following the approach in
["Testing Production AI Applications on AWS"](https://builder.aws.com/content/3KfiN7tGSyq1cAznvcG1d8Hhg3t/testing-production-ai-applications-on-aws).
(Approach summarized from the author's own AWS Builder Center article.)

## The three-layer testing pyramid for the review engine

### Bottom — graph/structure tests and focused prompt evals (cheap, no model cost)
- **Deterministic structure first (planned — not yet implemented).** Wherever code knows the answer,
  use code — never ask the model. For QuestionDoctor this is intended to mean: a `MULTIPLE_CHOICE`
  question has exactly one correct option, a `MULTIPLE_RESPONSE` question has two or more, option ids
  are unique, and the stem is non-empty — and these structural checks must run **before** any Bedrock
  call, dropping an invalid question without spending a model call. **None of these validators exist
  yet.** `ApplicableDimensions` (dimension selection from the supplied `ExamContext`) is implemented
  and unit-testable today, but it is not a structural *validator* and does not gate the Bedrock call.
  When built, the structural checks run in the normal build with no Bedrock call.
- **Topology tests (Stage 2+, when the review runs as a Koog strategy graph).** Assert the wiring —
  which nodes exist, reachability, and which edge a node takes for a given output (retry/self-correction
  boundaries especially) — without running node bodies or calling a model. A result-only test can pass
  even when an edge is miswired; topology tests catch that class of bug directly.
- **Focused prompt evals.** Call a real model to assess a single dimension's prompt in isolation (e.g.
  does the difficulty prompt return a well-formed, correctly-labelled judgment for a known-hard item).

### Middle — outcome evals of the full review (real model, tracked cost)
- Run the complete review for a scenario (a question + optional exam context) and assess the
  `ReviewReport` the caller actually receives.
- **Combine deterministic and semantic checks.** Deterministic: the report has one assessment per
  applicable dimension, every verdict is a valid enum, the evidence-basis/confidence invariant holds
  (an `INSUFFICIENT_BASIS` assessment is never high-confidence). Semantic (LLM judge): is the factual
  verdict correct for a known-flawed question, is the difficulty judgment reasonable, is the
  exam-style assessment on target.
- **Track cost and latency, generation vs. judge separately.** Review (generation) cost is what the
  app costs in production; judge cost is the price of measuring quality, paid only when evals run. Wrap
  the Bedrock client in a test-only decorator that records per-call token usage tagged with the current
  phase (REVIEW vs. JUDGE), and estimate cost from the Converse `usage` tokens × the per-token price
  for the model/region. The decorator lives only in the test source set — production code is unchanged.

### Top — judge calibration (quality check on the evaluator itself)
- A semantic judge is itself probabilistic; its scores are not ground truth. **Calibrate against
  human-labelled examples before trusting them.**
- Calibration loop: (1) create and label a representative set of review outputs — clear passes, clear
  failures, borderline cases, known failure modes; (2) let the judge evaluate the same outputs;
  (3) compare and inspect disagreements (confirm the human label first); (4) refine the judge
  instructions / scoring criteria — pay special attention to **false passes**; (5) re-run the set.
- **Make criteria specific.** Not "is this a good question?" but "does the marked answer match the
  reference material?", "is the stated difficulty justified for the target exam level?", "are the
  distractors plausible rather than obviously wrong?".
- **Use a different model for the judge than for review** as a precaution against shared failure modes
  (research shows judges may favour their own generations) — a precaution, not a substitute for
  calibration.
- Calibration is **not one-time**: re-run after changing the judge model, judge instructions, scoring
  criteria, or a review prompt. When the judge makes a new mistake, add that case to the calibration
  set as a regression example.

## How this maps to QuestionDoctor

- The **evidence-basis** distinction (`SUPPLIED_GUIDELINES` vs `MODEL_KNOWLEDGE` vs
  `INSUFFICIENT_BASIS`) is exactly the "verified evidence vs. model judgment" line this testing
  approach insists on. Evals must check that the engine labels judgments honestly, not just that it
  returns an answer.
- Deterministic structural validation (planned for Stage 1) and AI review are designed to be
  **complementary**: once the structural validators are built, structure is checked with code before
  spending a Bedrock call, and meaning is checked with the model. The structural validators are not
  implemented yet (see the Bottom-layer note above).

## Frameworks: Koog and Dokimos

QuestionDoctor uses two JVM AI frameworks, each at a specific layer. (Declared here as intent — not yet
wired into `build.gradle.kts`; add the dependencies when the corresponding stage/work begins. The
exact coordinates used by the sibling Examspresso build are a good reference.)

- **Koog** (JetBrains, `ai.koog:koog-agents`, + `ai.koog:prompt-executor-bedrock-client`) — the agent
  orchestration framework. **Stage 2+**: the review runs as a Koog **strategy graph** (setup → assess →
  validate → self-correct → finish) rather than one-shot Bedrock calls. Topology tests (bottom layer)
  assert that graph's wiring via Koog's test utilities (`ai.koog:koog-agents-test` /
  `getMockExecutor`), with no real model call. Stage 1 stays direct-Bedrock (per the runtime decision);
  Koog is not required until the agent graphs arrive.
- **Dokimos** (`dev.dokimos:dokimos-core`, `-kotlin`, `-junit`, `-koog`) — the **eval** framework,
  **test source set only**. It drives the middle and top layers: outcome evals of the full review, and
  the LLM-as-a-judge used for semantic checks and judge calibration. The `dokimos-koog` integration
  wraps a Koog judge strategy as the Dokimos judge model (`dev.dokimos.koog.asJudge { ... }`), and
  `LLMJudgeEvaluator` runs the semantic check against a configured threshold. Dokimos is never on the
  production request path.

Discovery rule (see `tech.md`): for Koog/Dokimos APIs use their official docs or the GitHub repo at the
pinned version — never read decompiled jars or the Gradle cache.

## Build & cost conventions

- Evals call real Bedrock and cost money — keep them **out of the normal build**. Tag them (e.g.
  `@Tag("bedrock-eval")`), gate them behind an env var (e.g. `BEDROCK_EVAL_ENABLED=true`), and run them
  with a dedicated Gradle task ("remocal": test code local, model remote via Bedrock).
- Run evals only when the relevant prompts, model, or graph change — **ask before running**, since each
  run has a small Bedrock cost.
- Unit/structure tests and deterministic checks run on every build at no model cost.
- Record **real measured** numbers (first-pass vs. after-correction quality, scenario pass rate,
  latency, generation/judge cost). Never invent performance or cost figures — in code, in steering, or
  in the article.

## TDD & maintainability

- Write the deterministic structural checks and domain-invariant tests first (TDD) — they are fast,
  free, and catch the structural class of bug before any model call.
- Treat every new failure as a prompt to improve one of the three layers: a structure test, an eval
  scenario, or the judge calibration set. AI quality is not tested once.
