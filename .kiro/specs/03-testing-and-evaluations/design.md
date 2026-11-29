# Design Document

> **Status (2026-11-26): design as built.** The strategy is in `docs/testing.md`; this file maps it to the code.

## Overview

Feature 3 builds the evaluation suite. Authoritative inputs:

- `#[[file:../../../docs/testing.md]]` — the six pillars, the three layers, what a managed loop makes
  untestable, the adversarial suite, execution and reporting
- `#[[file:../../../docs/agent-policies.md]]` — the rules each adversarial scenario attacks
- `#[[file:../../../docs/hackathon-requirements.md]]` — H4 (stress test) and H5 (failure disclosure)

Two rules shape every design choice here: **AgentCore Evaluations is the engine**, with Kotlin/JUnit
as a thin submit-and-assert layer; and **deterministic assertions never go to a judge** — they run as
Kotlin Lambda code-based evaluators inside the evaluation service.

## Components

| Area | Where | Notes |
|---|---|---|
| Scenario fixtures | `software/eval/src/main/resources/scenarios/*.json`, `scenario.schema.json`, `ScenarioValidator`, `SecretShapes` | SCN-001, ADV-001..007, CTL-001..007, MT-001A/B. Validated on every build. |
| Selection and repeats | `selection/EvalSelection.kt` (`ScenarioFilter`, `RepeatPolicy`, `RunPlan`), `harness/SuiteGate.kt` | Shared-session groups run adjacent and ordered; suites need an explicit `EVAL_ITERATIONS`. |
| Submit and collect | `harness/SubmitAndCollect.kt`, `harness/SuiteRun.kt` (test), `infra/aws/eval-aws` (SigV4 client, Logs Insights span collector, store snapshot) | Fresh server-generated session per inspection; waits for the root `invoke_agent` span (F-004); one inspection at a time. |
| Code-based evaluators | `software/infra/aws/agent-evaluators`, 15 `AWS::BedrockAgentCore::Evaluator` resources, SESSION level | One logical tool call per INTERNAL+CLIENT span pair (F-005); pinned on `live-spans/scn-001-repaired.json`. |
| Full flow | `ondemand/OnDemandEvaluation.kt`, `batch/BatchEvaluationRunner.kt`, `pillar/PillarEvaluatorCatalog.kt` | Built-ins mapped to pillars; outcome = policy gate AND pillar criteria (`ScenarioOutcomeEvaluator`). |
| Agent cost and latency | `harness/AgentRunUsage.kt` | From the session root span (whole-session tokens and duration). Prompt-eval cost comes from the adapters. |
| Run observation | `verdict/RunObservation.kt` | Verdicts, attempts, trajectory, call counts, per-dimension first pass vs after correction. Content-free. |
| Judge and calibration | `judge/`, `calibration/`, `resources/judge/rubric-v1.json`, `rubric-v2.json` | Hash-pinned rubrics; 18 draft labels, 12/6 split; one-shot held-out comparison. |
| Model comparison | `comparison/`, runner `EvalModelOverride`, `harness/ModelComparisonRemoteEval.kt` | One declared model per invocation; the matrix across invocations is not built. |
| Reporting | `report/ReportModel.kt`, `ReportBuilder.kt`, `ReportMarkdown.kt`, `ReportWriter.kt`, `ReportRedaction.kt`, `ArtefactVersions.kt`, `report.schema.json` | Schema and model kept in sync by a test; redaction gate on write. |
| Gradle wiring | `software/eval/build.gradle.kts`, root `build.gradle.kts` | Six gated tasks, tag per task, `verifyEvalTasksInert`, task-graph guard, Kover exclusion (F-005). |

## Decisions made while building

- **Tool inputs (F-006, F-007).** `review_question` and `validate_question_structure` take only `inspectionId` and
  load the stored original, so the agent has no copy to alter. The evaluators follow: `OriginalUnchanged` compares
  result digests, `ToolArgumentValidity` rejects a question payload.
- **Verdict (F-008).** A proposal whose re-review still requires a repair is `UNRESOLVED`. Open decision for the
  owner: whether a difficulty judgment alone (`TOO_EASY`, `TOO_DIFFICULT`) should block.
- **Policy evidence.** Session spans carry no Gateway decision. The evidence source is the `AWS/Bedrock-AgentCore`
  decision metrics (available) or Gateway trace spans (not configured). See `docs/testing.md`.
- **Model choice is never per request.** Comparison is one invocation per runner configuration.

## Open items

Tracked as task 17 in `tasks.md`: deploy and verify F-006/F-007; the policy-decision reader; the cross-invocation
model matrix; the live judge configuration check. Human review of the calibration labels is outside the code.
