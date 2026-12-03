# Feature demo: 07 Alerting for failed inspections (F-01)

Spec: [`.kiro/specs/07-wa-review-alerting-fix/`](https://github.com/elenavanengelenmaslova/exam-spector/tree/wa-review-alerting-fix/.kiro/specs/07-wa-review-alerting-fix). Final video:
[`alerting-before-after.mp4`](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/demo/07-wa-review-alerting-fix/alerting-before-after.mp4), **42.24 s** = `before.mp4` 17.2 s + middle screen 10.1 s +
`after.mp4` 17.54 s.

## How it was recorded

The owner recorded both scenes live in their own zsh with `asciinema` (`--idle-time-limit 2`, so idle gaps are capped
at 2 s). Commands were pasted by hand. There is no driver script and no fast-forward. Casts: [`before.cast`](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/demo/07-wa-review-alerting-fix/before.cast),
[`after.cast`](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/demo/07-wa-review-alerting-fix/after.cast). Exact commands: [`RECORDING.md`](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/demo/07-wa-review-alerting-fix/RECORDING.md).

## What the video shows, in order

1. **Before (17.2 s), stack at commit `3c77c57`, no alarms.** One line: POST an inspection, `sleep 12`, GET it.
   Result: inspection `XbKhiwBVIiO4QY4qkn5oPwwCz94qxtA2`, `"status":"FAILED","failureReason":"INTERNAL"`, `HTTP 200`.
   Then `aws cloudwatch describe-alarms --alarm-name-prefix examspector ...` returns `[]`, run twice.
2. **Middle screen (10.1 s)**, titled `AFTER FIX DEPLOY - deployment/aws/sam/template.yaml (excerpt)`. It is an excerpt
   copied verbatim from commit `2fd3b41`: `FailedInspectionsMetricFilter` and `FailedInspectionsAlarm`, with the
   `AlarmDescription` line omitted. It is not a live view of the file.
3. **After (17.54 s), stack at commit `2fd3b41`.** The same one-line command: inspection
   `ooDoDojNS3KhYoKt5lElo8Of_DJOvDF1`, `"status":"FAILED","failureReason":"INTERNAL"`, `HTTP 200`. Then
   `aws cloudwatch wait alarm-exists --alarm-names examspector-failed-inspections --state-value ALARM --region eu-west-1 && echo READY`
   prints `READY`. Then `describe-alarms` lists `examspector-failed-inspections` as `"ALARM"` and
   `examspector-api-5xx`, `examspector-inspection-runner-errors`, `examspector-inspection-runner-throttles` as `"OK"`.

The inspection fails the same way both times. What differs is that, after the deploy, an alarm exists and fires.
The `cd ~/Kiro/exam-spector` line at the start of the after scene is a harmless leftover from setup.

## Off camera (disclosed)

- Credentials and `$API` were exported before recording.
- The stack was rolled back to `3c77c57` before the before scene.
- A deny-only fault policy, `examspector-demo-fault` (`scripts/wa-demo/deny-harness.json`), was attached to the runner
  role so inspections fail with no model call.
- `./deploy.sh` ran between the scenes (not shown).
- The fault was **not** removed afterwards, despite what this line said until 2026-12-01. The policy `examspector-demo-fault` stayed attached to the runner role until the owner deleted it on 2026-12-01, after it made a fresh stress-test run fail on every inspection (F-031 in `docs/failure-log.md`).

## What the video does not show

- Notification delivery. No email subscription exists, so only alarm state is shown.
- The time from `FAILED` to `ALARM`. The wait starts after the GET. The figure in the write-up, about 81 s, is derived
  from an earlier run (task 8.1, `evidence/after-checks.txt`), plus or minus about 2 s.
- Return to `OK`. It is taken from alarm history (`ALARM` to `OK` after the fault was removed), not recorded.

## Cost

Estimated, not measured: no model call in either scene (the harness call is denied by the fault); well under USD 0.01
per scene. See F-030 in `docs/failure-log.md`.

## Earlier runs (withdrawn)

Earlier recordings used wrapper scripts on screen and were deleted. Their facts remain in
`docs/hackathon/well-architected-review/evidence/` (for example inspection `ZcHL-S5jESiLaqigQdyyNPscJKrz_MyY`, the
source of the 64 s measured and about 81 s derived figures). `after-checks.txt` task 9.1 describes a superseded
45.84 s video and is stale.
