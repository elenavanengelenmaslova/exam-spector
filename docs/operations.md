# ExamSpector operations runbook

Short runbook for the four alarms added in spec 07 (finding F-01). Everything below is read from
`deployment/aws/sam/template.yaml` and `scripts/wa-demo/fault.sh`.

**Status: not yet verified on a deployed stack.** The alarms, filters, topic and dashboard are declared
in the template and covered by local tests only. Nothing here has been observed firing, notifying or
returning to OK on a live stack. Re-check each section after the first deploy.

**Content-free rule.** Never read, copy or paste question text, options, exam context, reference
chunks, prompts, model responses or tool arguments into a ticket, chat or command output. Every command
below selects identifiers, statuses, reason names and counts only (`--query`, no message bodies). Do not
write account ids, ARNs, hosts or email addresses into this file or any committed file.

All commands assume region `eu-west-1` and an authenticated shell (`--region eu-west-1`).

## Alerting at a glance

| Item | Value |
|---|---|
| SNS topic | `examspector-alerts` (encrypted with the stack KMS key) |
| Email subscription | Optional. Created only when `AlarmNotificationEmail` is non-empty |
| Dashboard | `examspector-operations` (inspection counts and the four alarm states) |
| Threshold parameter | `FailedInspectionsAlarmThreshold` (default `1`); only the failed-inspections alarm uses it |
| Alarm shape | Period 60 s, 1 of 1 datapoints, `>=` threshold, missing data is not a breach |
| Notifications | Both ALARM and OK transitions publish to the topic |

The email subscription must be confirmed by the recipient from the SNS confirmation message before
notifications arrive. Pass the address on the command line only, never in `samconfig.toml`, a script
or a doc:

```bash
sam deploy --parameter-overrides AlarmNotificationEmail=<address> FailedInspectionsAlarmThreshold=1
```

Note that `--parameter-overrides` replaces the whole override list for that command, so repeat any
other non-default parameters you rely on. Omit `AlarmNotificationEmail` (or leave it empty) for no
email subscription; the alarms and dashboard still work.

## Alarms

### 1. `examspector-failed-inspections`

- **Measures:** custom metric `ExamSpector/FailedInspections`, produced by a log metric filter on the
  pattern `"store=fail"` in the inspection runner log group (`/aws/lambda/examspector-inspection-runner`).
  Sum per 60 s, alarms at `>= FailedInspectionsAlarmThreshold`.
- **Means:** an inspection finished as `FAILED`. This is a handled failure: the runner records it and
  returns normally, so Lambda `Errors` stays 0 and only this alarm sees it. Typical causes: harness
  call failed or was denied, a tool failed, a run limit was hit.
- **First action:**
  1. Check whether the demo fault switch is on (see below). If `ON`, this is expected during a demo.
  2. Find recent failures and the reason (identifiers and reason enum only):

     ```bash
     aws logs filter-log-events --region eu-west-1 \
       --log-group-name /aws/lambda/examspector-inspection-runner \
       --filter-pattern '"store=fail"' \
       --start-time $(( ($(date +%s) - 3600) * 1000 )) \
       --query 'events[].message' --output text
     ```

     Each line looks like `store=fail inspectionId=<id> reason=<REASON>`. The reason is one of
     `INVALID_ARGUMENTS`, `NOT_FOUND`, `TIMEOUT`, `INTERNAL`, `DENIED`.
  3. Read the reason: `DENIED` points at IAM or policy (including the demo fault); `TIMEOUT` at the
     harness or a tool; `INTERNAL` at an unexpected runner or tool error; `INVALID_ARGUMENTS` and
     `NOT_FOUND` at the request or the stored scope. Then check the runner's Errors and Throttles
     (alarms 2 and 3) for a wider fault.
  4. Do not re-run the inspection silently. Runner async retries are disabled on purpose; the caller
     resubmits if they want another run.
- **Returns to OK:** after a 60 s period with no `store=fail` line (the sum falls below the threshold).
  Missing data counts as OK, so an idle system returns to OK by itself. OK also notifies the topic.

### 2. `examspector-inspection-runner-errors`

- **Measures:** `AWS/Lambda` `Errors` for the inspection runner function, Sum per 60 s, `>= 1`.
- **Means:** the runner raised an unhandled error (crash, init failure, timeout of the function itself).
  Different from alarm 1: here the invocation failed, so the inspection may not have been recorded as
  `FAILED` at all.
- **First action:**

  ```bash
  aws cloudwatch get-metric-statistics --region eu-west-1 --namespace AWS/Lambda \
    --metric-name Errors --dimensions Name=FunctionName,Value=examspector-inspection-runner \
    --start-time $(date -u -v-1H +%Y-%m-%dT%H:%M:%SZ) --end-time $(date -u +%Y-%m-%dT%H:%M:%SZ) \
    --period 60 --statistics Sum --query 'Datapoints[].[Timestamp,Sum]' --output text
  ```

  (On Linux use `date -u -d '1 hour ago' ...`.) Take the function name from the stack resources, not
  from this doc. Then list error lines by level and exception class only, never the full message:

  ```bash
  aws logs filter-log-events --region eu-west-1 \
    --log-group-name /aws/lambda/examspector-inspection-runner \
    --filter-pattern '?ERROR ?Exception' \
    --start-time $(( ($(date +%s) - 3600) * 1000 )) \
    --query 'events[].[timestamp,logStreamName]' --output text
  ```

  Look at one stream in the console only if needed, and keep the content-free rule in mind. If it
  started right after a deploy, roll back (below).
- **Returns to OK:** after a 60 s period with zero `Errors`.

### 3. `examspector-inspection-runner-throttles`

- **Measures:** `AWS/Lambda` `Throttles` for the inspection runner, Sum per 60 s, `>= 1`.
- **Means:** the runner could not start because of a concurrency limit. Asynchronous invocations are
  retried by Lambda for a limited time and may then be dropped, so an inspection can stay stuck in
  `ACCEPTED` or `RUNNING` without ever reaching `FAILED` (see known gaps).
- **First action:** check Throttles and concurrent executions for the runner, and any reserved
  concurrency on the function or account-level contention:

  ```bash
  aws cloudwatch get-metric-statistics --region eu-west-1 --namespace AWS/Lambda \
    --metric-name Throttles --dimensions Name=FunctionName,Value=examspector-inspection-runner \
    --start-time $(date -u -v-1H +%Y-%m-%dT%H:%M:%SZ) --end-time $(date -u +%Y-%m-%dT%H:%M:%SZ) \
    --period 60 --statistics Sum --query 'Datapoints[].[Timestamp,Sum]' --output text
  aws lambda get-function-concurrency --region eu-west-1 --function-name examspector-inspection-runner
  ```

  Ask callers to pause submissions, then raise limits only through the stack or a quota request.
- **Returns to OK:** after a 60 s period with zero `Throttles`.

### 4. `examspector-api-5xx`

- **Measures:** `AWS/ApiGateway` `5XXError` for the stack's REST API, stage `prod`, Sum per 60 s, `>= 1`.
- **Means:** the API returned a server error to a caller (integration failure, Lambda error behind the
  API, or a gateway-level fault). Client errors (4XX) do not count.
- **First action:** confirm the count, then look at the Lambda behind the route (the API handler) for
  errors in the same minute, as in alarm 2, using the identifiers only:

  ```bash
  aws cloudwatch get-metric-statistics --region eu-west-1 --namespace AWS/ApiGateway \
    --metric-name 5XXError \
    --dimensions Name=ApiName,Value=exam-spector Name=Stage,Value=prod \
    --start-time $(date -u -v-1H +%Y-%m-%dT%H:%M:%SZ) --end-time $(date -u +%Y-%m-%dT%H:%M:%SZ) \
    --period 60 --statistics Sum --query 'Datapoints[].[Timestamp,Sum]' --output text
  ```

  If it began after a deploy, roll back. Responses carry only `{"error": "..."}` with no internal
  detail, so the cause is in the Lambda logs, not the response.
- **Returns to OK:** after a 60 s period with no 5XX responses.

## Rollback

Redeploy the previous known-good commit with the normal path. Removing an alarm change is a stack
change, so there is no separate switch.

```bash
git checkout <previous-good-commit>
./deploy.sh --yes        # or without --yes to review the changeset first
```

Remember to pass `AlarmNotificationEmail` again on that command if you want the subscription kept;
the address is never stored in the repository. Return to your branch afterwards.

## Demo fault switch

`scripts/wa-demo/fault.sh` can deliberately make inspections fail, to demonstrate alarm 1. It puts a
deny-only inline policy named `examspector-demo-fault` on the single role
`examspector-inspection-runner-role`, denying `bedrock-agentcore:InvokeHarness` and
`bedrock-agentcore:InvokeAgentRuntime`. The runner's harness call then fails and the inspection ends
`FAILED` with no model call.

`on` deliberately persists after the command returns, so **always verify it is off after a demo**.

Check:

```bash
scripts/wa-demo/fault.sh status        # prints ON or OFF only
```

Remove (any of the three):

```bash
DEMO_FAULT_CONFIRM=yes scripts/wa-demo/fault.sh off
```

```bash
aws iam delete-role-policy --role-name examspector-inspection-runner-role \
  --policy-name examspector-demo-fault
```

Or use `DEMO_FAULT_CONFIRM=yes scripts/wa-demo/fault.sh with-fault -- <command>`, which always removes
the fault when the command ends. After removal, run `status` again and expect `OFF`. IAM changes can
take a short time to propagate. Once the fault is off and no new failures occur, alarm 1 returns to OK
after the next quiet 60 s period.

The fault policy lives outside the stack. A stack redeploy does not remove it, and it must never be
left on in a stack that real callers use.

## Known gaps

- **F-02: a stuck `RUNNING` inspection is not alerted.** If the runner dies or is dropped after setting
  `RUNNING` and before recording a result (for example after a throttle or a function timeout), no
  `store=fail` line is written and alarm 1 stays quiet. Alarms 2 and 3 may fire, but a stuck inspection
  with no Lambda error is invisible. Items expire through the table TTL. Treat a caller reporting an
  inspection that never finishes as an incident even with all alarms OK.
- Alarm thresholds are a first guess and have not been tuned against real traffic.
- Everything in this runbook is unverified on a deployed stack until the first deploy is checked.
