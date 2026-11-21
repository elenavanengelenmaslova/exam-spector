# Design Document

> **PLACEHOLDER.** The strategy is already designed in `docs/testing.md`; this file holds the
> implementation design once the requirements' acceptance criteria are agreed.

## Overview

Feature 3 builds the evaluation suite. Authoritative inputs:

- `#[[file:../../../docs/testing.md]]` — the six pillars, the three layers, what a managed loop makes
  untestable, the adversarial suite, execution and reporting
- `#[[file:../../../docs/agent-policies.md]]` — the rules each adversarial scenario attacks
- `#[[file:../../../docs/hackathon-requirements.md]]` — H4 (stress test) and H5 (failure disclosure)

Two rules shape every design choice here: **AgentCore Evaluations is the engine**, with Kotlin/JUnit
as a thin submit-and-assert layer; and **deterministic assertions never go to a judge** — they run as
Kotlin Lambda code-based evaluators inside the evaluation service.

## Sections to write

- **Scenario fixtures** — JSON schema, versioning, the adversarial fields, ground-truth metadata.
- **Harness layer** — submitting a scenario, correlating spans, collecting results, repeat handling.
- **Code-based evaluators** — one Lambda per mandatory assertion, their level, and their IAM.
- **Full-flow evals** — on-demand vs batch, which built-in evaluators map to which pillar.
- **Adversarial suite** — per-scenario design, fresh-session handling, external-state verification.
- **Judge and calibration** — rubric, versioning, the split, the agreement/confusion-matrix report.
- **Model comparison** — the per-invocation override mechanism, what is held constant, judge
  independence (D8).
- **Reporting** — JSON and Markdown schemas, the pillar organisation, measured-versus-estimated cost.
- **Gradle wiring** — tags, tasks, env gates, scenario filter, repeat count.
