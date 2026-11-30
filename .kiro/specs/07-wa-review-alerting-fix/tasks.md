# Implementation plan: alerting for failed inspections (F-01)

Order matters: reproduce and record the failure first, write the tests and see them fail, then change the
template, then deploy with approval, then record the after. **[APPROVAL]** marks a step that needs the owner's
explicit yes in the session before it runs. Work on a new branch off the current commit so the diff shows only
this feature.

- [x] 1. Prepare
  - [x] 1.1 Create branch `wa-review-alerting-fix` off the current commit. Leave unrelated uncommitted work
        (spec 06, `bin/`) out of this branch's commits; stage by file name.
  - [x] 1.2 Confirm `evidence/before-measure.txt` is committed as the before record.
  - [x] 1.3 Read-only: `aws apigateway get-rest-apis --query 'items[].name'` to settle the API alarm dimensions
        (design section 3).
  - [x] 1.4 Check the prerequisites: `aws sts get-caller-identity --query Account --output text` is **not** run
        on screen (it prints the account id); instead confirm login with a call that prints nothing sensitive
        (`aws cloudwatch describe-alarms --alarm-name-prefix examspector --query 'length(MetricAlarms)'`). Check
        `asciinema`, `agg`, `ffmpeg`, `ffprobe`, `jq` versions. If login is expired or a tool is missing, stop
        and tell the owner.
  - _Requirements: 1.2, 5.5, execution assumptions_

- [x] 2. Reproduce the silent failure on the deployed stack (before state)
  - [x] 2.1 **[APPROVAL]** Confirm the deployed stack matches the commit in `evidence/before-measure.txt`
        (compare `aws cloudformation get-template` resource counts and a function code SHA with a local build;
        read-only). If it differs, stop and ask.
  - [x] 2.2 Write `scripts/wa-demo/fault.sh` (`on`, `off`, `status`) per design section 5, with the confirmation
        variable, the single-role guard, the `trap` cleanup and no credential, account id or ARN output.
        Test the guards locally with `bash -n` and a dry-run mode that prints what it would do.
  - [x] 2.3 **[APPROVAL]** Turn the fault on, submit one inspection with `scripts/demo-inspection.sh`, observe
        `FAILED`, turn the fault off, verify `status` is `OFF`.
  - [x] 2.4 Record: inspection id, status and reason, `describe-alarms --alarm-name-prefix examspector` returns
        none, runner Lambda `Errors` for the window is 0, elapsed seconds, cost (measured or estimated).
  - [x] 2.5 Write the entry in `docs/failure-log.md` **before** any fix: input, actual response, root cause (no
        alert exists; handled failures are not Lambda errors), planned fix layer (infrastructure), cost.
  - [x] 2.6 Write both plans now, before recording anything: `S1-before.plan` and `S3-after.plan` under
        `docs/demo/07-wa-review-alerting-fix/`, with **identical command lines** (only `#` narration differs).
        Commands: fault status, fault on, submit the inspection, poll, `aws cloudwatch describe-alarms
        --alarm-name-prefix examspector --query 'MetricAlarms[].[AlarmName,StateValue]' --output text`, the runner
        `Errors` metric query, wait-for-alarm with a printed clock, fault off, fault status.
  - [x] 2.7 **[APPROVAL]** Record the **before** scene now, while the stack still has no alarms:
        `record.sh 07-wa-review-alerting-fix S1 before` (credentials loaded inline, `scan.sh` must pass). The
        before scene can only be recorded before the deploy in task 7. Also record `S0-finding` (after-only
        scene, no AWS call needed).
  - _Requirements: 2.1-2.7, 10.1, 10.2_

- [x] 3. Tests first (see them fail)
  - [x] 3.1 Add `AlertingContractTest` in the orchestrator contract tests (design section 8).
  - [x] 3.2 Add `MetricFilterPatternTest`, with a captured real `store=fail` sample line from task 2.
  - [x] 3.3 Extend `IamContractTest`: allow the CloudWatch key statement by Sid, scope-check it, add the
        unscoped negative control.
  - [x] 3.4 Run `./gradlew :software:infra:aws:agent-orchestrator:test`; keep the red output as evidence.
  - _Requirements: 4.1, 4.2_

- [x] 4. Verify the filter pattern against a real line (free, read-only)
  - [x] 4.1 `aws logs test-metric-filter` with pattern `"store=fail"` against the sample line; it must match one
        event. Repeat for `"store=complete"` and `"feature-unavailable"`.
  - [x] 4.2 Confirm `"store=fail"` does not match a `store=complete` line.
  - _Requirements: 3.1_

- [x] 5. Change the template
  - [x] 5.1 Add parameters `AlarmNotificationEmail` (default `""`) and `FailedInspectionsAlarmThreshold`
        (default `1`), and the email condition.
  - [x] 5.2 Add `AlertTopic` with the stack key, and the optional subscription.
  - [x] 5.3 Add the scoped CloudWatch statement to `StackKmsKey`.
  - [x] 5.4 Add the three metric filters on the runner log group.
  - [x] 5.5 Add the four alarms with alarm and OK actions, `notBreaching`, 60 s period.
  - [x] 5.6 (SHOULD) Add `OperationsDashboard`.
  - [x] 5.7 Run `sam validate --lint` (exit 0) from `deployment/aws/sam/`.
  - [x] 5.8 Run the new tests: now green. Run `./gradlew testLocal`: green.
  - [x] 5.9 Confirm by `git diff --stat` that no Kotlin source file under `software/**/src/main` changed.
  - _Requirements: 3.1-3.8, 4.1-4.6_

- [x] 6. Operations notes
  - [x] 6.1 Write `docs/operations.md`: each alarm, meaning, first action, how the fault demo is removed.
  - [x] 6.2 Update `docs/architecture.md` and `docs/agent-policies.md` only where a statement is now false (for
        example "no alarms").
  - _Requirements: 3.8_

- [x] 7. Deploy the fix **[APPROVAL]**
  - [x] 7.1 Show the changeset (`./deploy.sh` with the confirmation prompt). It must contain only additions plus
        the key-policy update. Stop on any replace or remove.
  - [x] 7.2 Deploy. Optional: pass `AlarmNotificationEmail` on the command line only; confirm the subscription
        by email. Never write the address to a file.
  - [x] 7.3 Read-only checks: four alarms exist in the expected state; the topic is encrypted; metric filters
        exist; `measure.sh` shows the after counts.
  - _Requirements: 5.1-5.4_

- [x] 8. Prove the after state (same fault, same input) **[APPROVAL]**
  - [x] 8.1 Record `S3-after` with `record.sh 07-wa-review-alerting-fix S3 after` (it refuses unless the command
        lines equal `S1-before`): fault on, same inspection, `FAILED`, wait for `ALARM`; note the elapsed time and
        the `StateReason`.
  - [x] 8.2 Fault off, verify `OFF`, wait for the alarm to return to `OK`, record it.
  - [x] 8.3 If an email address was set, record that the notification arrived (no address in the record).
  - [x] 8.4 Save `evidence/after-measure.txt` from `measure.sh`.
  - [x] 8.5 Append to the failure-log entry: fix layer, re-run evidence with inspection id, alarm latency, cost.
  - _Requirements: 6.1-6.6, 10.1, 10.2_

- [ ] 9. Record the video (under 3 minutes, shorter if possible) with the `transparent-demo` skill
  - [-] 9.1 `S0-finding` and `S1-before` were recorded in task 2; write and record `S2-change` after the deploy.
        `S3-after` is recorded in task 8 and must contain command lines identical to `S1-before`.
  - [ ] 9.2 Dry-run `S2-change` without recording; trim until nothing is padded; the sum must stay well under 2:59, with disclosed speed-ups.
  - [ ] 9.3 Kiro records `S2-change` with the `transparent-demo` skill (credentials loaded inline);
        `scan.sh` must pass before any render or publish.
  - [ ] 9.4 Assemble: S0, S1, S2, S3, S4 (title card from the measured numbers). Check total length is under
        3:00 (at most 2:59) with `ffprobe`. Add captions that disclose speed-ups.
  - [ ] 9.5 Upload the video (owner's account) and record the link in the write-up.
  - _Requirements: 7.1-7.7_

- [ ] 10. Re-run the skill and write up
  - [ ] 10.1 In a fresh Kiro chat, run the skill with the exact prompt from Requirement 1.3.
  - [ ] 10.2 Save `05-wa-review-after.md` with a diff table of changed rows. Statuses change only with evidence.
  - [ ] 10.3 Write `04-submission-writeup.md` from the measured results and the final video only (Requirement 8),
        about 400 words, including *What the video shows* with real timestamps and the video URL. Ask the owner for
        the URL after the upload (task 9.5); leave `VIDEO_URL_PENDING` until then.
  - [ ] 10.4 Check every number in the write-up against `evidence/` and the failure log.
  - [ ] 10.5 Update `docs/articles/hackathon-log.md` and the living article with a short entry.
  - [ ] 10.6 Update `docs/hackathon/well-architected-review/README.md` (status, result table, submission checklist,
        links to the write-up and video) and `01-process.md` (what was changed after the review; ask the owner for
        the skill install command and fill the TODO). Leave `02-wa-review-report.md` unchanged as the before record.
  - _Requirements: 8.1-8.10, 9.1-9.4, 10.3_

- [ ] 11. Public repository readiness (checklist only; does not publish)
  - [ ] 11.1 Run `scan.sh` on the docs, recordings and demo artefacts.
  - [ ] 11.2 Search the repository and git history for account ids, ARNs with account ids, API hosts, email
        addresses, keys and tokens. List findings for the owner; rewrite nothing without approval.
  - [ ] 11.3 List hygiene items (tracked `bin/`, `.jqwik-database`, `.pyc`, unrelated uncommitted work) and ask.
  - [ ] 11.4 Confirm `LICENSE` and `NOTICE` are unchanged; add README links to the review, spec, write-up, video.
  - [ ] 11.5 Stop. Making the repository public is the owner's separate decision.
  - _Requirements: 11.1-11.5_

## Definition of done

- `measure.sh` after: alarms 4, SNS topics 1, metric filters 3.
- Same fault and input: before no alarm, after `ALARM`, latency measured and in the write-up.
- `sam validate --lint` exit 0; `./gradlew testLocal` green; no `src/main` Kotlin file changed.
- Video under 3:00, as short as the content allows, with identical before and after commands, recorded with `transparent-demo`; `scan.sh` clean.
- Write-up about 400 words, measured numbers only; skill re-run saved.
- Fault policy confirmed absent at the end.
