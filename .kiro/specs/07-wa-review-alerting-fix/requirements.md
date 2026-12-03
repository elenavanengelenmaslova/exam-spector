# Requirements: Well-Architected review fix F-01, "nothing alerts anyone when the app fails"

## Introduction

This spec delivers the hackathon entry "ask for feedback, then take it": run the **Well-Architected Review skill
from the Agent Toolkit for AWS** on a project built on AWS, pick a recommendation, implement it for real, and
prove the before and after. Judged equally on technical innovation, craft and execution, usefulness and impact,
and creativity and storytelling. Submission: a short write-up, a video of **3 minutes or less** (ours: as short as the content allows) showing before
and after, and a link to the code.

**What the review found.** The skill's full review of ExamSpector (261 best practices, report in
`docs/hackathon/well-architected-review/02-wa-review-report.md`) has two **High** rows, **OPS06-BP01** (create
actionable alerts) and **REL06-BP03** (send notifications with real-time processing and alarming). They share one
cause, finding **F-01**: the SAM template has **0** `AWS::CloudWatch::Alarm`, **0** `AWS::SNS::Topic` and **0**
dashboards, so a failing run raises no alert.

**Why this one.** It is the highest severity in the report. It was chosen because it is High.

**Why it is subtle (design input).** The inspection runner catches every exception and records `FAILED` in
DynamoDB (`InspectionRunner.run`), then returns normally. Lambda therefore reports **no error**. An alarm on the
Lambda `Errors` metric alone would stay silent for the very failures that matter. The failure is already logged
as a content-free line (`store=fail inspectionId=... reason=...`, `DynamoRepairStore.fail`). A CloudWatch **metric
filter** can turn that line into an alarm metric with **no application code change**.

**The demo (owner's brief).** Make the app fail and show there is no alarm. Deploy the fix. Make the app fail the
same way again and show an alarm. The video must be **under 3 minutes** and as short as the content needs; it is not padded.

**Out of scope:** F-02 (an inspection stuck `RUNNING` if the runner dies), tracing, deployment safety, scanning,
budgets and the other findings; any change to the agent, the verdict, the tools, the Cedar policies, retries
(they stay disabled on purpose) or the inherited reviewer; making the repository public (a separate, explicit
decision, see Requirement 11).

## Execution assumptions

- **The owner is already logged in to AWS** (default region `eu-west-1`) in the CLI profile that Kiro's shell can
  use. Kiro runs the commands and the recordings; the owner does not type them.
- Each command Kiro runs is a **fresh shell**. Credentials are therefore loaded inline for each recording or AWS
  call with the `transparent-demo` skill's own method (`aws configure export-credentials --format env`, evaluated
  before `record.sh`, never inside a plan and never printed).
- IF the login has expired or a call is denied for credentials, THEN Kiro SHALL stop and tell the owner to log in
  again. Kiro SHALL NOT try to sign in, create keys or change profiles.
- Kiro records **terminal scenes only**. A shot of the Kiro chat window (the skill prompt) SHALL be recorded by the
  owner with a screen recorder, or omitted; the video does not depend on it.
- Tools required by the skill (`asciinema`, `agg`, `ffmpeg`, `ffprobe`, `jq`, `curl`, `aws`) SHALL be checked first;
  anything missing is reported and installed only with the owner's approval.
- The approval points marked **[APPROVAL]** in `tasks.md` still apply: the owner says yes in the session before the
  IAM deny is turned on, before any inspection is submitted, and before the deploy.

## Glossary

- **Silent failure**: an inspection that ends `FAILED` and produces no alert to any person.
- **Fault switch**: the reversible demo mechanism that makes the harness call fail (Requirement 2).
- **Before state**: the deployed stack and repository at the commit recorded in `evidence/before-measure.txt`.

## Requirements

### Requirement 1: Trace the fix to the skill's finding

**User story:** As a judge, I want to see that the fix comes from the skill's review, so I can score how well the
review was used.

1. THE spec, the write-up and the video SHALL name the two rows, OPS06-BP01 and REL06-BP03, and the finding F-01,
   with the report path and the evidence lines (`template.yaml`, resource counts).
2. THE before state SHALL be measured by `docs/hackathon/well-architected-review/measure.sh` and kept in
   `evidence/before-measure.txt`. It shows `0` alarms, `0` SNS topics and `0` dashboards.
3. THE skill SHALL be run by name in Kiro with the prompt "Use the Well-Architected Review skill of Agent Toolkit to
   review this project." for the final after-run (Requirement 9). The skill copy in
   `.kiro/skills/aws-well-architected-review/` SHALL be left unmodified.

### Requirement 2: Reproduce the silent failure safely and repeatably

**User story:** As the owner, I want to make the deployed app fail on demand, cheaply and reversibly, so the
before and after use the same trigger.

1. THE fault switch SHALL be a deny-only inline IAM policy on the runner role, denying
   `bedrock-agentcore:InvokeHarness` and `bedrock-agentcore:InvokeAgentRuntime`, so the runner's harness call
   fails with an access error. No application code, template or model setting is changed to cause the fault.
2. THE fault SHALL make an inspection end `FAILED` (reason `INTERNAL`) quickly and with **no model call**, so each
   triggered failure costs approximately nothing. The cost SHALL still be recorded as measured or estimated.
3. THE fault switch SHALL be a script with `on`, `off` and `status`. It SHALL touch only the runner role and only a
   policy named `examspector-demo-fault`, SHALL refuse to run unless an explicit confirmation variable is set, and
   SHALL remove the policy on exit, on interrupt and on error.
4. IF the fault policy exists when a scene starts or ends, THEN the scene SHALL fail loudly. The policy SHALL be
   absent when the demo is finished, and the demo SHALL verify and print that.
5. THE script SHALL never print credentials, account ids or ARNs.
6. BEFORE any fix is written, THE before-state failure SHALL be reproduced once on the deployed stack and recorded
   in `docs/failure-log.md` with date, inspection id, the exact input, the actual response, the root cause (no
   alert exists), the measured time and cost. (Repo rule: document before fixing.)
7. THE reproduction SHALL show, with real output, that the inspection is `FAILED`, that **no alarm exists**
   (`describe-alarms` with the `examspector` prefix returns none), and that the runner's Lambda `Errors` metric
   did not move (so Lambda-level alarming alone would not have caught it).

### Requirement 3: Alerting delivered as infrastructure code only

**User story:** As an operator, I want to be told when inspections fail, so I do not learn about it from a caller.

1. THE template SHALL define a **metric filter** on the runner log group `/aws/lambda/examspector-inspection-runner`
   that counts log lines matching the existing failure line (`store=fail`), publishing a metric
   `FailedInspections` in a namespace `ExamSpector`. The pattern SHALL be checked with `aws logs
   test-metric-filter` against a real log line before deploy.
2. THE metric filters SHALL carry **no dimensions and no content**. The log lines they read already carry only
   ids, enums and counts. No application code is changed to emit them.
3. THE template SHALL define these standard CloudWatch alarms, each with an alarm action and an OK action to the
   stack topic, `TreatMissingData: notBreaching`:
   - `FailedInspections` at or above a threshold parameter (default `1`) in one 60 second period;
   - runner Lambda `Errors` at or above `1` (catches init failure, timeout and out of memory);
   - runner Lambda `Throttles` at or above `1`;
   - API Gateway `5XXError` at or above `1`.
4. THE template SHALL define one SNS topic encrypted with the **stack customer-managed key**. The key policy SHALL
   gain one statement allowing `cloudwatch.amazonaws.com` to use the key for this topic's publishes, fenced by
   `aws:SourceAccount` and `aws:SourceArn`. (CloudWatch alarms cannot publish to a topic encrypted with an
   AWS-managed key.)
5. THE template SHALL accept an **optional** `AlarmNotificationEmail` parameter, default empty. WHEN set, it SHALL
   create one email subscription. The address SHALL never be committed to the repository or the docs.
6. THE template SHOULD define one dashboard showing completed, failed and feature-unavailable counts (metric
   filters on `store=complete` and the feature-unavailable line) and the four alarms' states.
7. THE new metric filters, alarms and topic SHALL NOT change any existing resource's behaviour: no change to
   function code, handlers, timeouts, retries, policies or the harness.
8. EACH alarm SHALL have a stated meaning and first action in a short runbook section added to
   `docs/architecture.md` or a new `docs/operations.md` (also moves OPS05-BP01).

### Requirement 4: Safety, least privilege and tests first

1. THE configuration-contract tests SHALL be written and seen **failing** before the template change, and SHALL
   assert: each of the four alarms exists with alarm and OK actions; the topic is encrypted with the stack key; the
   key policy statement is scoped; no new wildcard action or resource is introduced; every metric filter targets
   the runner log group and has no dimensions; the alarm names carry the `examspector-` prefix.
2. THE existing `IamContractTest` and the other contract tests SHALL still pass unchanged in meaning.
3. `sam validate --lint` SHALL exit 0 after the template change. Pre-existing warnings are acceptable, new errors
   are not.
4. `./gradlew testLocal` SHALL be green. It makes no model or AWS call.
5. THE content-free logging rule SHALL still hold: no question, option, context, chunk, prompt or response text is
   added to any log, metric name, alarm name or notification.
6. NO existing IAM statement SHALL be broadened. The only new IAM-relevant change is the KMS key-policy statement
   in 3.4.

### Requirement 5: Deploy only with explicit approval, and be able to undo it

1. NOTHING SHALL be deployed, and no IAM policy attached, without the owner's explicit approval in the session.
2. BEFORE deploying, THE changeset SHALL be reviewed: it SHALL contain only additions (topic, filters, alarms,
   optional subscription, optional dashboard) and the key-policy update. IF it contains a replacement or removal of
   an existing resource, THEN the deploy SHALL stop.
3. THE deploy SHALL use `./deploy.sh` with the changeset confirmation, from the owner's shell credentials.
4. THE rollback SHALL be redeploying the previous commit. The write-up SHALL state it.
5. THE before state SHALL be recorded from the **currently deployed** stack, and the owner SHALL confirm it
   matches the commit in `evidence/before-measure.txt`. IF it does not, THEN the stack SHALL be brought to that
   commit first, with approval.

### Requirement 6: The after state, with the same fault

1. AFTER deploy, THE same fault switch and the same inspection input SHALL be used to trigger the same failure.
2. THE `FailedInspections` alarm SHALL reach `ALARM`, and the elapsed time from the inspection's failure to the
   state change SHALL be **measured and reported** (target: within 5 minutes; the target is not a claim).
3. WHEN `AlarmNotificationEmail` was set, THE notification SHALL be received, and THE demo SHALL show alarm state
   and state reason, never the topic ARN or the address.
4. AFTER the fault is removed and the alarm window passes, THE alarm SHALL return to `OK`.
5. THE other three alarms SHALL be shown in state `OK` or `INSUFFICIENT_DATA` and listed, so the viewer sees the
   whole set exist.
6. THE metric filter SHALL be shown to count the failure: the `FailedInspections` datapoint for the demo window.

### Requirement 7: The video, under 3 minutes

**User story:** As a judge, I want a clear before and after that respects my time.

1. THE final video SHALL be **under 3:00** (hard limit 2:59, because the hackathon limit is 3:00 and a platform re-encode can add time). It SHOULD be shorter when there is little to show: the expected length is about 2 minutes, and no scene SHALL be padded or slowed to fill time.
2. THE video SHALL show, in order: the review's finding, the failure with no alarm (before), the change, the same
   failure with an alarm (after), and a one-line close.
3. THE terminal scenes SHALL be recorded with the repo's **`transparent-demo` skill** (`.kiro/skills/transparent-demo/`,
   `record.sh <feature> <scene> before|after`, with `run.sh` and `scan.sh`): every command visible exactly as run, no
   credentials, no fake or edited output, and the **before and after scenes run the same command lines** (only `#`
   narration may differ), enforced by `record.sh`. Plans live in `docs/demo/07-wa-review-alerting-fix/` and the
   feature demo markdown follows the skill's `feature-demo.md` template.
4. WAITING time SHALL be handled openly: IF a scene is sped up or an idle gap is trimmed, THEN the video SHALL
   show a visible real clock or elapsed counter and a caption saying so. Output SHALL never be written by hand.
5. EVERY recorded artefact SHALL pass `scan.sh` (no credentials, account id, ARN or API host) before rendering or
   publishing. Commands SHALL use `--query` so alarm and topic ARNs are never printed.
6. THE video SHALL be captioned and readable at 1080p; text on screen SHALL be large enough to read.
7. THE video file or link SHALL be recorded in the write-up. The recording plan, scene list and timings SHALL be
   committed under `docs/demo/07-wa-review-alerting-fix/`.

### Requirement 8: The write-up (a required deliverable of this spec)

**User story:** As a judge, I want a short, honest account of what was built, what the skill said, why this was
chosen and what changed.

1. A file `docs/hackathon/well-architected-review/04-submission-writeup.md` SHALL exist, **no longer than about 400
   words** in its main body, with these headings: *What I built*, *The recommendation the skill surfaced*, *Why I
   chose it*, *What I changed*, *Before and after*, *What the video shows*, *What I did not fix*, *Links*.
2. *What I built* SHALL describe ExamSpector in two or three sentences and mark what is derived from an earlier review service by the same author.
3. *The recommendation* SHALL name OPS06-BP01 and REL06-BP03 as the skill reported them, the prompt used, and that
   the skill ran inside Kiro.
4. *Why I chose it* SHALL say plainly that it was the **highest severity in the report**, and add the reason it
   matters (a handled failure raises no Lambda error).
5. *What I changed* SHALL list the resources added and state that no application code changed.
6. *Before and after* SHALL give **measured** numbers only: the `measure.sh` counts, the inspection result, the
   alarm state, and the measured alarm latency. Anything estimated SHALL be labelled estimated. No invented figure.
7. *What I did not fix* SHALL list the other findings (at least F-02) and state the review's limits (repository
   evidence only, nothing verified live by the skill).
8. *What the video shows* SHALL describe the final video scene by scene in plain sentences with the real start
   times (for example "0:12 before: the app fails and no alarm exists"), its total length, and the fact that every
   terminal scene was recorded with the `transparent-demo` skill with identical before and after commands and any
   speed-up captioned. It SHALL be written from the **final rendered video** (checked with `ffprobe` and by
   watching it), never from the plan.
9. *Links* SHALL point to the repository, the report, the spec and the **video URL**. The owner uploads the video
   (Kiro cannot), so until the owner supplies the URL the write-up SHALL carry a visible placeholder
   `VIDEO_URL_PENDING`, and Kiro SHALL NOT declare the write-up finished while the placeholder remains.
10. THE write-up SHALL be written after the measured results and the final video exist and SHALL be checked against them.
11. THE write-up SHALL contain no account id, ARN, email address or credential.

### Requirement 9: Prove the improvement with the skill itself

1. AFTER the fix, THE skill SHALL be run again, in a fresh Kiro chat, with the exact prompt in Requirement 1.3.
2. THE rows OPS06-BP01 and REL06-BP03 SHALL be re-assessed against the new evidence. The report SHALL be added as
   `05-wa-review-after.md` with a **diff table of changed rows**, and the original report SHALL stay unchanged.
3. THE rows SHALL change status only if the evidence supports it (for example `Partially Implemented` if there is
   alerting but no runbook yet). A status SHALL NOT be changed to look better.
4. `measure.sh` SHALL be re-run and its output kept as `evidence/after-measure.txt`.

### Requirement 10: Failure and cost documentation

1. THE repo's discipline SHALL apply: the observed silent failure is recorded in `docs/failure-log.md` before the
   fix, with the fix and re-run evidence added after, never rewritten.
2. EVERY remote action SHALL record cost: inspection runs, alarm and topic cost, any model call. Figures SHALL be
   labelled measured or estimated, and an unavailable figure SHALL be reported as unavailable.
3. THE living article `docs/articles/building-examspector-managed-agent.md` and `docs/articles/hackathon-log.md`
   SHALL gain a short entry for this work once the results exist.

### Requirement 11: Public repository readiness (shared with the second hackathon)

1. THE owner intends to make the repository public for this hackathon and a second one. THIS spec SHALL NOT make it
   public. Making it public is a separate step needing explicit approval.
2. BEFORE publication, a pre-publication pass SHALL scan the repository, the docs, the recordings and the git history
   for account ids, ARNs with account ids, API host names, email addresses, keys and tokens, using the repo's
   `scan.sh` and a history search. Findings SHALL be listed for the owner. Nothing SHALL be rewritten in history
   without explicit approval.
3. THE pass SHALL list repository hygiene items that look poor in a public repo and ask the owner: about 512 tracked
   `bin/` build outputs, `.jqwik-database` files and a `.pyc` (finding F-10), and the unrelated uncommitted work
   (spec 06) in the tree.
4. THE `LICENSE` (Apache 2.0) and `NOTICE` SHALL be present and unchanged.
5. THE README SHALL link the review, the spec, the write-up and the video.

## Success criteria (one line each)

- `measure.sh`: alarms `0 -> 4`, SNS topics `0 -> 1` (dashboards `0 -> 1` if built).
- The same fault, the same input: before **no alarm**, after **alarm in ALARM state**, latency measured.
- No application code changed; `testLocal` and `sam validate --lint` green.
- Video under 3:00, as short as the content allows, using the same commands before and after, recorded with the `transparent-demo` skill.
- Write-up at about 400 words with measured numbers only.
- The skill's re-run shows OPS06-BP01 and REL06-BP03 moved, with evidence.
