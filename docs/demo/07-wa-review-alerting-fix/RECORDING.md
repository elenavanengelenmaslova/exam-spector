# Recording the before/after video (owner steps)

Direction decided by the owner: roll the stack back to commit `3c77c57` (no alarms), record BEFORE, then record AFTER,
which deploys the fix on camera (fast-forwarded), then join them with an `AFTER FIX` card. Nothing here has been run.
Status: **not recorded**.

Scenes: [`raw-before.plan`](raw-before.plan), [`raw-after.plan`](raw-after.plan). Every command is raw; the only
script on screen is `./deploy.sh` (fast-forwarded, output to `/tmp/demo-deploy.log`, followed by a raw status check).

## What you need to know first

- The alerting template change is **uncommitted** in the working tree (`git diff HEAD -- deployment/aws/sam/template.yaml`
  shows 183 added lines). `HEAD` has the same template as `3c77c57`. The AFTER scene's `./deploy.sh` deploys the
  **working-tree** template, so do not stash, reset or commit-and-revert it between the rollback and the AFTER recording.
- Request body: `scripts/demo-inspections/01-wrong-answer-key.json` is already the exact body
  `scripts/demo-inspection.sh` posts (`--data-binary @file`), so no derived body file was written.
- The fault is the deny-only policy in `scripts/wa-demo/deny-harness.json`, identical (compared with `jq -S`) to the
  document embedded in `scripts/wa-demo/fault.sh`.
- `--skip-build` reuses the existing jars (`examspector-api.jar`, `examspector-agent-tools.jar`,
  `examspector-agent-orchestrator.jar`, `examspector-agent-evaluators.jar` under `software/infra/aws/*/build/libs/`),
  which exist. No `src/main` Kotlin changed for this fix, so they match the deployed code.
- `./deploy.sh --yes` runs `sam deploy --no-confirm-changeset`: no prompt.

## a. Setup (own shell, off screen, same shell for every step below)

```bash
eval "$(aws configure export-credentials --format env)"
export AWS_REGION=eu-west-1
export API="$(aws cloudformation describe-stacks --stack-name exam-spector \
  --query "Stacks[0].Outputs[?OutputKey=='ApiBaseUrl'].OutputValue" --output text)"
```

`ApiBaseUrl` ends in `/prod` with no trailing slash, so `"$API/v1/inspections"` is correct. Check that nothing was
left over from an earlier run (prints nothing sensitive):

```bash
test -n "$API" && test "$API" != None && echo API-set
test -n "$AWS_SESSION_TOKEN" && echo token-set   # the plans send x-amz-security-token; if this fails, see Notes
aws iam list-role-policies --role-name examspector-inspection-runner-role --query 'PolicyNames' --output text
```

The last command must print no `examspector-demo-fault`.

## b. Roll the stack back to `3c77c57` (no alarms)

```bash
git show 3c77c57:deployment/aws/sam/template.yaml > deployment/aws/sam/template.before.yaml
cd deployment/aws/sam
sam deploy --template-file template.before.yaml --stack-name exam-spector
```

`samconfig.toml` supplies `capabilities`, `resolve_s3`, `region` and `confirm_changeset = true`. At the prompt, check
the changeset before answering `y`. Expected, and nothing else:

- Remove: `AlertTopic`, `AlertTopicEmailSubscription` (only if it existed; it does not by default),
  `FailedInspectionsMetricFilter`, `CompletedInspectionsMetricFilter`, `FeatureUnavailableMetricFilter`,
  `FailedInspectionsAlarm`, `RunnerErrorsAlarm`, `RunnerThrottlesAlarm`, `ApiServerErrorsAlarm`, `OperationsDashboard`.
- Modify: `StackKmsKey` (the CloudWatch key statement goes away).
- Stop and answer `n` on any Add, any Replacement, or any Remove of the table, key, functions, Gateway or harness.

Then clean up and verify:

```bash
rm template.before.yaml
cd ../../..
aws cloudwatch describe-alarms --alarm-name-prefix examspector --query 'length(MetricAlarms)'
```

It must print `0`. Also `git status --short deployment/aws/sam/` must show only `template.yaml` as modified.

## c. Record BEFORE

```bash
bash .kiro/skills/transparent-demo/scripts/record.sh 07-wa-review-alerting-fix raw-before
```

## d. Record AFTER (deploys the fix on camera)

```bash
bash .kiro/skills/transparent-demo/scripts/record.sh 07-wa-review-alerting-fix raw-after
```

`record.sh` only compares command lines automatically for the `-before`/`-after` naming. These two scenes use the
single-scene form, so check the shared core yourself first (expected output: the three added lines only):

```bash
diff <(grep -v '^#' docs/demo/07-wa-review-alerting-fix/raw-before.plan) \
     <(grep -v '^#' docs/demo/07-wa-review-alerting-fix/raw-after.plan)
```

## e. Join

```bash
bash .kiro/skills/transparent-demo/scripts/concat.sh 07-wa-review-alerting-fix raw-before raw-after alerting-before-after
```

Default card text is `AFTER FIX`. Check the total against 2:59.

## f. Safety

If a recording stops early (Ctrl-C, a failing step), remove the fault at once, then check:

```bash
aws iam delete-role-policy --role-name examspector-inspection-runner-role --policy-name examspector-demo-fault
aws iam list-role-policies --role-name examspector-inspection-runner-role --query 'PolicyNames' --output text
```

(The first command errors with `NoSuchEntity` if the policy was already removed; that is fine.) The fault role is the
runner role, so while it is attached no inspection can start the harness. If the AFTER recording stopped before the
deploy finished, run `./deploy.sh --skip-build --yes` yourself. The stack must end with four alarms:

```bash
aws cloudwatch describe-alarms --alarm-name-prefix examspector --query 'length(MetricAlarms)'
```

It must print `4`. Never run a recording with the stack left at the rollback template.

## What the outputs contain (checked from code and template, not by running)

- POST `202` body: `inspectionId` and `status` only (`InspectionAcceptedResponse`).
- GET body for a failed inspection: `inspectionId`, `status`, `failureReason`, and `sessionId`/`stopReason` when set
  (`InspectionStatusResponse`; null fields are omitted). The `sessionId` is a correlation id, not an ARN or host. No
  account id appears. The full body is shown, then a visible `jq '{status, failureReason}'` selects two fields.
- `describe-stacks` status prints one word (`UPDATE_COMPLETE` expected, not checked). `list-role-policies` prints policy
  names or nothing. The deploy log (`/tmp/demo-deploy.log`) holds hosts and ARNs and stays off screen.
- `scan.sh` runs inside `record.sh` and blocks rendering if anything leaks.

## Notes and limits

- **Session token:** `run.sh` requires only the key id and secret, but the plans send
  `x-amz-security-token: $AWS_SESSION_TOKEN`, so the plan is refused if it is unset. With long-lived keys (no token),
  the plan would need that header removed in both plans.
- **`aws cloudwatch wait alarm-exists`** polls every 5 s for 40 attempts (200 s) and then exits non-zero, which stops
  the demo. The previous measured alarm latency was about 81 s after `FAILED`, so this should fit; the wait is not
  extended.
- **The `cat` of the request body is 37 lines** on a 120x40 terminal, so the top scrolls off. Use
  `DEMO_SIZE=120x60` to keep it all visible.
- Narration says what to look at, never a result. Nothing was made non-raw except the deploy step, which is the
  permitted exception.

## Estimates (not measured)

- Cost: **estimated** well under 0.01 USD per recording. No model call (the harness call is denied by the fault).
  Two stack deploys (CloudFormation and SAM deployments carry no direct charge), a few alarm and metric-filter
  hours, and API and Lambda requests in the free tier range.
- Real time: rollback 3 to 6 min; BEFORE about 1.5 min real (25 s of it sleeps); AFTER about 6 to 10 min real
  (deploy 3 to 6 min, wait up to 3 min).
- Video length: BEFORE about 60 to 90 s; AFTER about 70 to 100 s with the deploy and waits fast-forwarded to about
  1 s each; with the card, the joined video is estimated at 2:20 to 3:10. That upper end exceeds the 2:59 budget, so
  check the `concat.sh` report and shorten with `DEMO_PAUSE=0.5` if needed.
