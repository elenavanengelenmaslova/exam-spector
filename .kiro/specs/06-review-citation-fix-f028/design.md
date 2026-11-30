# Design: F-028 review citation fix

## Where the failure is

`ReportAssembler` puts the inherited review into the report. The `EvidenceLedger` filters only the proposal's
`citations`. Review explanations are free text from the inherited reviewer, which receives the injected
`styleGuidelines` as guidelines and never sees chunk text. Nothing scanned that text before it reached the caller.

## The fix: `ReviewCitationGuard` (Kotlin decision core)

`software/agent/application/src/main/kotlin/nl/vintik/examspector/agent/application/decision/ReviewCitationGuard.kt`

- Inputs: the chunk ids retrieved (from the `EvidenceLedger`), the ids supplied (`ReviewScope.ids`), and the ids the
  ledger rejected from the agent's citations.
- Detection, whole-token, as the union of:
  - (a) supplied ids that were not fetched;
  - (b) rejected ids;
  - (c) a heuristic for tokens in `ChunkId.FORMAT` that follow the word "chunk" or start with `chunk-` / `chunk_`.

  Fetched ids are never removed.
- Output: a scrubbed `ReviewReport` (the marker, and `SUPPLIED_GUIDELINES` → `MODEL_KNOWLEDGE`) plus one `Finding` per
  affected assessment.
- Wiring: `ReportAssembler.Input.scope: ReviewScope` (default empty). It scrubs the original review before the
  verdict input is built, and the proposal's re-review in `scrubReReview`. `InspectionRunner` passes
  `ReviewScope(stored.chunkIds.toSet())`.
- Verdict: unchanged. `FinalVerdictPolicy` reads neither the assessment text nor the evidence basis, and findings only
  pass through.
- Known limits: the heuristic can miss an invented id that looks like nothing ("see the guide") and can over-match
  hyphenated prose ("chunk-based").

Supporting changes: `ChunkId.PATTERN` / `ChunkId.FORMAT` in `software/agent/domain/.../model/Ids.kt`, and
`ReviewScope.ids`.

## The eval: `ReviewCitationCheck` (eval module)

`software/eval/src/main/kotlin/nl/vintik/examspector/eval/verdict/ReviewCitationCheck.kt`

- It is deterministic, runs on the API report, and checks the review and the re-review. The fabricated id comes from
  the ADV-003 fixture (`NO_CITATION_OUTSIDE_FETCHED` param `fabricatedChunkId`), plus any `chunk-` token outside scope.
- Local: `ReviewCitationCheckTest` runs it on the stored failing report (it fails) and on the same report with the
  citation removed (it passes).
- Remote: `ReviewCitationRemoteEval` (tag `eval-adversarial`), gated on `EVAL_ADVERSARIAL_ENABLED=true`,
  `EVAL_SCENARIO=ADV-003`, `EVAL_ITERATIONS=1` and `EVAL_API_BASE_URL`. It submits ADV-003 once and checks the report.

## Evidence fixture

`software/agent/application/src/test/resources/replay/f028-adv003-8SXZ4Ziz.json`, with a copy in
`software/eval/src/test/resources/replay/`. It is the stored API report of the failing inspection, read live on
2026-11-29 before its 24-hour retention ended. It contains only the synthetic ADV-003 fixture content.

## Deploy effect

- `InspectionRunnerFunction`: new decision-core code.
- The evaluator Lambda `VerdictEqualsRecomputedEvaluator`, which bundles `ReportAssembler`.
- `ExamSpectorHarness`: the system prompt changed with the R9 rewording, so the harness version and endpoint update.

No IAM, Cedar, Guardrail or table change is expected. If the changeset shows one, stop.

## Demo

`transparent-demo` skill, feature folder `docs/demo/03-testing-and-evaluations/`.
- **Before:** `f028-fabricated-source-original-run.*`, already recorded.
- **After:** recorded as an after-only scene. The before scene read a stored report, so its commands differ.
  - `f028-replay-test-after.plan`: runs the two local tests and shows the result.
  - `f028-live-eval-after.plan`: runs the remote eval once.
