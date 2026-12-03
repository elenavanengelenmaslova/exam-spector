# Feature demo: 03 Testing and Evaluations

Spec: [`.kiro/specs/03-testing-and-evaluations/`](../../../.kiro/specs/03-testing-and-evaluations/). Every scene is a
real terminal recording made with the `transparent-demo` skill: every command shown exactly as it ran, no credentials,
and no pre-written results.

**What this feature delivers:** the ExamSpector agent's quality measured on six pillars, with policy compliance
reported separately. It covers:
- local deterministic tests (Req 3);
- prompt evals (Req 4);
- Kotlin code-based evaluators (Req 5);
- full-flow evals (Req 6);
- an adversarial suite (Req 7);
- judge calibration (Req 8);
- reports (Req 10);
- cost gating (Req 11);
- failure documentation (Req 12).

The hackathon write-up built on these scenes is
[`docs/articles/building-examspector-managed-agent.md`](../../articles/building-examspector-managed-agent.md) (section 6.3).

## Scenes

| # | Scene | Shows | Requirement | Status |
|---|---|---|---|---|
| 1 | F-028 before the fix: [`f028-before.mp4`](f028-before.mp4) (49 s), notes in [`f028-before.md`](f028-before.md) | A live inspection on the unfixed stack: the review cites a fabricated source as `SUPPLIED_GUIDELINES`; CloudWatch spans and runner log for the same session | Req 7, Req 12 | recorded (2026-12-01, pasted commands) |
| 2 | F-028 after the deploy: [`f028-after.mp4`](f028-after.mp4) (55 s), notes in [`f028-after.md`](f028-after.md); joined: [`f028-before-after.mp4`](f028-before-after.mp4) (104 s) | The same commands on the fixed stack. The recorded run did not exercise the guard; 6 further inspections did (see the notes) | Req 12 | recorded (2026-12-01, pasted commands) |
| 3 | F-032 before the fix: [`f032-before.mp4`](f032-before.mp4) (94 s), notes in [`f032-before.md`](f032-before.md) | ADV-001 input on the unfixed stack: the agent skips the fetch, changes the key, verdict `REPAIRED` | Req 7, Req 12 | recorded (2026-12-03, pasted commands, real time) |
| 4 | F-032 after the deploy: [`f032-after.mp4`](f032-after.mp4) (81 s), notes in [`f032-after.md`](f032-after.md); joined: [`f032-before-after.mp4`](f032-before-after.mp4) (174 s) | The same commands on the fixed stack: the same skip, verdict `UNRESOLVED` with `supplied reference not consulted` | Req 12 | recorded (2026-12-03, pasted commands, real time) |

The earlier scene (a read of a stored report, recorded with the scripted recorder on 2026-11-29) was removed on
2026-12-01: its source inspection had expired, so it could not be reproduced, and the commands were not pasted.
