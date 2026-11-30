# Fix candidates and the before/after plan

Nothing here has been implemented. The hackathon asks for **one well-executed fix that is measurably better
and proven before and after**. These are the candidates the review surfaced, ranked, with a concrete proof
for each. Pick one; the recommended one is marked.

Source of every claim: [02-wa-review-report.md](02-wa-review-report.md). Baseline numbers:
[evidence/before-measure.txt](evidence/before-measure.txt), produced by [measure.sh](measure.sh).

## How the candidates compare

| | Candidate A (recommended) | Candidate B | Candidate C |
|---|---|---|---|
| Fix | **Every inspection reaches a terminal state** (F-02), with its first alarm (F-01) | **Alerting and dashboard** (F-01) | **Tracing, API logs, explicit role and KMS log group** (F-03, F-07) |
| Pillars | Reliability, Operations | Operations, Reliability | Operations, Security |
| BPs moved | REL11-BP03, OPS06-BP02, REL04-BP04, REL05-BP04, REL06-BP03 | OPS06-BP01, REL06-BP03, REL11-BP06, OPS02-BP02 | OPS01-BP04, REL06-BP07, SEC04-BP01, SEC03-BP01, SEC08-BP02 |
| Risk fixed | Medium plus part of the High | **High** | Medium and Low |
| Effort | about 2 days | about 1-2 days | about 1 day |
| Proof without AWS spend | Yes (real handler code, fakes, injected clock) | Partly (template counts and contract tests) | Partly (template counts) |
| Story | "A failure that is never recorded is the worst kind" | "We could not see it break" | "We did not follow our own rules on one function" |
| Innovation (judging) | **High**: pure Kotlin policy in the existing decision core | Medium: standard pattern | Low |

### Why A is recommended

- It is the finding that is **specific to this product**. ExamSpector's promise is *a failure is never a
  success and never silent* (rule 8, `FinalVerdictPolicy`). The review found one path where that promise
  does not hold: the async runner dies without writing a terminal state.
- It is **provable without spending money or deploying**, which suits a three-minute before/after video.
- It extends the repo's own pattern (deterministic decision core + configuration-contract test), so the
  fix is idiomatic and small.
- It naturally includes the **first alarm** (a slice of F-01), so the story covers both the High and the
  Medium finding without sprawling.

If you prefer the single High finding, choose B. If you want the safest and quickest, choose C.

---

## Candidate A in detail

### What the review found (F-02)

Evidence read from the code (not yet reproduced; step 1 of the demo reproduces it):

- The runner is an asynchronous `Event` target. `EventInvokeConfig` sets only `MaximumRetryAttempts: 0`
  (`template.yaml:1467-1468`). There is **no `OnFailure` destination or DLQ** and no
  `MaximumEventAgeInSeconds` (default 6 hours).
- `InspectionRunner.run` records `FAILED` only if the handler code runs and `store.fail` succeeds. If
  initialization fails (the template says a missing `HARNESS_*` setting "fails the SnapStart init"), the
  function times out, runs out of memory, or the failure write itself fails, **nothing writes a terminal
  state**.
- `GET /v1/inspections/{id}` returns whatever status is stored. `DynamoRepairStore.snapshot()` does not
  read `createdAt`, so there is no staleness rule: the caller sees `ACCEPTED` or `RUNNING` until the item
  expires (24 h) and then `404`.
- State updates only require `attribute_exists`, so a duplicate delivery of the at-least-once async event
  could re-run the harness and overwrite a `COMPLETED` item.

### The change (small, additive, reversible)

1. **Pure decision rule (application layer, no AWS):** `InspectionLifecyclePolicy`. Given status,
   `createdAt`, `now` and the runner's maximum run time, a non-terminal inspection older than the maximum
   plus a margin is reported as `FAILED` with the existing fixed reason `TIMEOUT`. Terminal states are
   never changed. It lives next to `FinalVerdictPolicy` and is tested the same way (examples plus jqwik
   properties). No new `FailureReason` value and no OpenAPI change are needed.
2. **Store:** `snapshot()` also returns `createdAt`; `markRunning`, `complete` and `fail` become
   conditional on the current status (only `ACCEPTED -> RUNNING -> terminal`), so a duplicate delivery
   cannot overwrite a result.
3. **API handler:** `GET` applies the policy. The threshold comes from one SAM parameter,
   `RunnerTimeoutSeconds`, which also sets the runner's `Timeout` (single source, the same pattern as the
   harness limits), so the two cannot drift.
4. **SAM:** on the runner, `MaximumEventAgeInSeconds` about 600 and an `OnFailure` destination (an SQS queue
   with SQS-managed encryption; the message carries only the inspection id). One CloudWatch alarm on that
   queue and one on runner `Errors`, to an SNS topic. The runner role gets `sqs:SendMessage` on that one
   queue only.
5. **Tests first (the repo's rule):** a configuration-contract test that the runner has a failure
   destination, bounded event age, an encrypted queue, an alarm, and no wildcard IAM; a path test for the
   policy; a handler test with an injected clock.

Out of scope on purpose: retries stay disabled (the security decision "no silent re-run against a paid
model" is kept), and no change is made to the agent, the verdict, the tools or the policy engine.

### The proof

**Zero-cost, deterministic (the video's main proof).** Uses the real `InspectionApiHandler` with in-memory
fakes and an injected clock, in the orchestrator module's existing test style.

| Check | Before (today) | After |
|---|---|---|
| Runner accepted the event and never ran. Poll after 1 h | still `ACCEPTED` | `FAILED`, reason `TIMEOUT` |
| Runner marked `RUNNING` and died. Poll after 1 h | still `RUNNING` | `FAILED`, reason `TIMEOUT` |
| A `COMPLETED` item receives a late duplicate `fail`/`markRunning` | overwritten | rejected by the condition, `COMPLETED` kept |
| A healthy run still finishes inside the window | `COMPLETED` | `COMPLETED` (no false positives) |
| `measure.sh`: failure destinations on the runner | `0` | `1` |
| `measure.sh`: alarms | `0` | `2` |
| `measure.sh`: `MaximumEventAgeInSeconds` | `0` | `1` |
| `measure.sh`: store writes guarded by status | `0` | one per guarded transition (3 expected; the count pattern in `measure.sh` is adjusted to the final code) |
| `sam validate --lint` | passes | passes |
| `./gradlew testLocal` | green | green plus the new tests |

The "before" column is captured by writing the new tests first and running them against today's code
(they fail), then keeping that red output as the before evidence, and re-running after the change.

**Live check (optional, needs your explicit approval to deploy).** After `./deploy.sh`, submit one real
inspection and show a normal run still reaches `COMPLETED`, and show the alarm and queue exist. Cost: one
normal inspection. A live reproduction of the *stuck* state is not proposed: the runner reads its
configuration from the published `live` version, so forcing an init failure would mean publishing a broken
version or using a throwaway stack. The deterministic proof above covers that case honestly.

### Three-minute video outline

| Time | Shot |
|---|---|
| 0:00-0:20 | Kiro chat: the exact prompt, the skill activating, the corpus gate printing 261 best practices |
| 0:20-0:50 | The report: scorecard, F-02 in plain words, the evidence lines in `template.yaml` and `InspectionApiHandler` |
| 0:50-1:30 | **Before:** run `measure.sh` (zeros) and the new test (red): "inspection still RUNNING after 1 hour" |
| 1:30-2:10 | **The change:** the policy file, the conditional write, the SAM diff (short) |
| 2:10-2:50 | **After:** the same test green, `measure.sh` counts changed, `sam validate --lint` and `testLocal` green |
| 2:50-3:00 | Close: one fix, measured, and the next findings listed |

The repo already has a `transparent-demo` skill for recording a real terminal session with no fake output.
Use it so the video shows real commands and real results.

### Risks and what could go wrong

- A threshold shorter than the real run time would mark healthy runs `FAILED`. Mitigation: threshold =
  runner timeout + margin, from the same SAM parameter, plus a property test that no run inside the window
  is ever reported failed.
- Conditional writes could reject a legitimate transition. Mitigation: transition table tested
  exhaustively; the store tests already use the DynamoDB request shape.
- The SAM change touches IAM. Mitigation: `IamContractTest` extended first; no wildcard actions.
- The `bin/` and in-flight spec 06 changes are in the working tree. Do the fix on its own branch so the
  diff shows only this work.

## Candidates B and C in short

**B, alerting.** Add an SNS topic (CMK), alarms on runner `Errors`/`Throttles`, API `5XXError`/`429`,
`FAILED` count through an EMF metric, and one dashboard. Proof: `measure.sh` alarms `0 -> n`; an alarm
forced to `ALARM` with `set-alarm-state` for the video. Weakness: it adds capability but shows no
changed behaviour of the product.

**C, quick wins.** `Tracing: Active` in Globals, API tracing and access logs, explicit role and CMK log
group for `ReviewFunction`. Proof: `measure.sh` tracing settings `0 -> 1` (set once in `Globals`, so it applies to all 22 functions), functions with explicit role
`21 -> 22`, log groups with CMK `21 -> 22`; one X-Ray trace screenshot. Weakness: configuration only.

## Decisions needed from you

1. **Which candidate?** (A recommended.)
2. **Branch:** do the work on a new branch off the current commit so the diff is clean.
3. **Deploy:** the proof above needs no deployment. A live smoke check needs your explicit approval.
4. **Install command:** fill in the TODO in [01-process.md](01-process.md).
5. **Failure log:** if the stuck state is reproduced, the repo's own rule says to record it in
   `docs/failure-log.md` before fixing. The tests-first red run is that record.

---

## DECISION (2026-11-29): fix F-01, the High finding (candidate B)

The owner chose to act on the **High** findings. The report has two High rows, **OPS06-BP01** (actionable
alerts) and **REL06-BP03** (real-time alarming). They share one cause, so they are fixed together as F-01.
F-02 (candidate A) stays a documented Medium finding and is the natural next step.

### Scope: smallest change that moves both High rows

1. **Metrics (content-free):** the runner and API emit CloudWatch Embedded Metric Format lines for
   inspection outcome (`COMPLETED`, `FAILED`, feature-unavailable), failure reason and run duration.
   Dimensions are ids-free enums only, never question text (the content-free logging tests are extended to
   the metric path).
2. **Alarms (SAM):** runner `Errors`, runner `Throttles`, API `5XXError`, and a `FailedInspections`
   metric alarm, all to one SNS topic encrypted with the stack key.
3. **One dashboard** showing the same signals.
4. **Tests first:** configuration-contract tests that every alarm has an action, the topic is encrypted,
   there is no wildcard IAM, and metric dimensions carry no free text.

### Before and after proof

| Check | Before | After |
|---|---|---|
| `measure.sh`: `AWS::CloudWatch::Alarm` | `0` | 4 |
| `measure.sh`: `AWS::SNS::Topic` | `0` | 1 |
| `measure.sh`: `AWS::CloudWatch::Dashboard` | `0` | 1 |
| Force a failing run (kill switch off is not a failure, so use a test inspection that fails) | silent: only a `FAILED` row in DynamoDB | alarm goes to `ALARM`, notification sent |
| `sam validate --lint`, `testLocal` | green | green plus new contract tests |

The live alarm demonstration needs a deploy, which needs your explicit approval. Without a deploy the proof
is the template counts and contract tests, plus `aws cloudwatch set-alarm-state` on the deployed stack
if you approve deploying.

Re-run the Well-Architected skill after the change; OPS06-BP01 and REL06-BP03 should move from
`Not Implemented` to `Implemented` or `Partially Implemented`, which is the before/after for the story.
