# Feature demo: 07 Alerting for failed inspections (F-01)

Spec: [`.kiro/specs/07-wa-review-alerting-fix/`](../../../.kiro/specs/07-wa-review-alerting-fix/). The demo is recorded
with the `transparent-demo` skill using raw commands only: every command shown exactly as it ran, no credentials, and
no pre-written results.

**What this feature delivers:** alarms and a notification topic, as infrastructure code only, so a failed inspection
reaches an operator (Requirements 3 and 4), shown by reproducing the same failure before and after the deploy
(Requirements 2 and 6) and recorded for the video (Requirement 7).

## Scenes

| # | Scene | Shows | Requirement | Status | Cost |
|---|---|---|---|---|---|
| 1 | [Raw before](RECORDING.md) (`raw-before.plan`) | raw-command failed inspection on the stack rolled back to `3c77c57` (no alarms) | Req 2, 7, 10 | not recorded (planned) | paid, tiny: no model call; well under 0.01 USD (estimated) |
| 2 | [Raw after](RECORDING.md) (`raw-after.plan`) | the same core commands, with the fix deployed on camera (fast-forwarded) | Req 5, 6, 7, 10 | not recorded (planned) | paid, tiny: no model call, one deploy; well under 0.01 USD (estimated) |
| 3 | `alerting-before-after.mp4` | raw before + `AFTER FIX` card + raw after (`concat.sh`) | Req 7 | not recorded (planned) | free |

Status is real: a scene is "recorded" only when its video, plan and scene markdown exist in this folder. **The new demo
is pending.** The shared core command lines of the two plans are byte-identical (checked with `diff` on the non-`#`
lines; only the deploy, `describe-stacks` and `wait alarm-exists` lines exist in the after plan alone). Owner steps,
exact commands, estimates and safety: [`RECORDING.md`](RECORDING.md).

## Earlier runs (not published)

These runs happened before the raw-command direction. Their videos were withdrawn and deleted because they used
project wrapper scripts on screen. The facts remain in `docs/hackathon/well-architected-review/evidence/` and
`docs/failure-log.md` (F-030).

| Inspection | Run | Outcome (quoted from the evidence files) |
|---|---|---|
| `w359sJqDbPMPstC80Nzh3FlSGOczr4XV` | manual reproduction (`before-reproduction.txt`, `store-fail-sample.txt`) | `Status: FAILED  failure: INTERNAL  stop: None`; runner log `store=fail ... reason=INTERNAL`; no alarms existed |
| `1FRYd3_FVNZLYMp-cufjqFzIP4XcYLzG` | old before recording (`before-reproduction.txt`) | `Finished in 9s`, `Status: FAILED  failure: INTERNAL  stop: None`; alarm wait ended `NO_SUCH_ALARM` for 297 s |
| `ZcHL-S5jESiLaqigQdyyNPscJKrz_MyY` | old after recording (`after-checks.txt`) | `Finished in 10s`, `Status: FAILED  failure: INTERNAL  stop: None`; alarm `ALARM` at 10:04:26Z, 64 s after the wait started (measured) |
