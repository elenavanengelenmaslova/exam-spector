# Design: alerting for failed inspections (Well-Architected finding F-01)

## 1. The problem in one picture

```mermaid
flowchart LR
    A[Caller POST /v1/inspections] --> B[InspectionApiFunction]
    B -->|Event invoke| C[InspectionRunnerFunction]
    C -->|InvokeHarness| D[AgentCore Harness]
    C -->|try/catch: any exception| E[(DynamoDB status = FAILED)]
    C -.->|returns normally| F[Lambda reports Errors = 0]
    E -.->|no alarm, no topic, no dashboard| G[Nobody is told]
```

`InspectionRunner.run` catches every `Exception`, records `FAILED` with a fixed reason and returns. Lambda sees a
successful invocation, so the built-in `Errors` metric stays at zero. This is by design (a failed run must be
recorded, never retried) and it is also why **alarming on Lambda errors alone cannot work** for this workload.

## 2. The fix in one picture

```mermaid
flowchart LR
    C[Runner] -->|existing log line: store=fail inspectionId=... reason=...| L[(Runner log group, CMK)]
    L -->|AWS::Logs::MetricFilter, no dimensions| M[ExamSpector / FailedInspections]
    M --> A1[Alarm: failed inspections]
    LM[AWS/Lambda Errors, Throttles] --> A2[Alarm: runner errors]
    LM --> A3[Alarm: runner throttles]
    API[AWS/ApiGateway 5XXError] --> A4[Alarm: API 5xx]
    A1 & A2 & A3 & A4 -->|alarm + OK actions| T[SNS topic, stack CMK]
    T -->|optional| Mail[Email subscription]
```

Why a metric filter and not new code:

| Option | Verdict |
|---|---|
| **Metric filter on the existing content-free log line** | **Chosen.** No application code, no new IAM for the app, no SDK dependency, reversible by redeploy. The line already exists and is already covered by the content-free logging tests. |
| EMF lines emitted from Kotlin | Needs a code change and a log-format change; slf4j-simple prefixes each line, so a JSON line needs a separate writer. More surface for the same result. |
| `cloudwatch:PutMetricData` from the runner | Adds an SDK dependency and a `Resource: "*"` IAM grant the repo's least-privilege rule forbids. |
| Alarm on Lambda `Errors` only | Misses handled failures (section 1). Kept as a second alarm because it does catch init failure, timeout and out of memory. |
| Lambda failure destination | Also silent for handled failures. Belongs to finding F-02, out of scope. |

## 3. Resources added (SAM, `deployment/aws/sam/template.yaml`)

| Logical id | Type | Purpose |
|---|---|---|
| `AlertTopic` | `AWS::SNS::Topic` | One topic, `KmsMasterKeyId` = stack key |
| `AlertTopicEmailSubscription` | `AWS::SNS::Subscription` | Only if `AlarmNotificationEmail` is non-empty (`Conditions`) |
| `FailedInspectionsMetricFilter` | `AWS::Logs::MetricFilter` | Pattern `"store=fail"`, metric `ExamSpector/FailedInspections`, value 1, no dimensions |
| `CompletedInspectionsMetricFilter` | `AWS::Logs::MetricFilter` | Pattern `"store=complete"` (dashboard only) |
| `FeatureUnavailableMetricFilter` | `AWS::Logs::MetricFilter` | Pattern `"feature-unavailable"` (dashboard only) |
| `FailedInspectionsAlarm` | `AWS::CloudWatch::Alarm` | `Sum >= FailedInspectionsAlarmThreshold` in `60` s, 1 of 1, `notBreaching` |
| `RunnerErrorsAlarm` | `AWS::CloudWatch::Alarm` | `AWS/Lambda Errors`, `FunctionName=examspector-inspection-runner`, `Sum >= 1` |
| `RunnerThrottlesAlarm` | `AWS::CloudWatch::Alarm` | `AWS/Lambda Throttles`, same function, `Sum >= 1` |
| `ApiServerErrorsAlarm` | `AWS::CloudWatch::Alarm` | `AWS/ApiGateway 5XXError`, `Sum >= 1` |
| `OperationsDashboard` | `AWS::CloudWatch::Dashboard` | SHOULD: counts and alarm states |

New parameters: `AlarmNotificationEmail` (default `""`), `FailedInspectionsAlarmThreshold` (default `1`).
Alarm names use the prefix `examspector-` so `describe-alarms --alarm-name-prefix examspector` lists exactly them.

Open point to settle with a read-only call before writing the alarm: the exact `ApiName` and `Stage` dimension
values for the SAM API (`aws apigateway get-rest-apis --query 'items[].name'`). If the name is auto-generated,
set an explicit `Name` on `ExamSpectorApi` only if the changeset shows an in-place update.

**Settled (task 1.3, read-only, eu-west-1):** `ExamSpectorApi` sets no `Name`, so SAM names it after the stack
(`stack_name = "exam-spector"` in `samconfig.toml`). `get-rest-apis --query 'items[].name'` lists exactly one
`exam-spector` (the account holds other APIs, none with this name). The stage is `prod` (`StageName: prod`).
Alarm dimensions: `ApiName=exam-spector`, `Stage=prod`. Prefer `!Ref AWS::StackName` over a literal, and
no `Name` change is needed.

### Verify the filter before deploy (free, read-only)

`aws logs test-metric-filter --filter-pattern '"store=fail"' --log-event-messages '<a real line>'` with a real
`store=fail` line copied from the deployed log group. The pattern must also **not** match the `store=complete`
and `Inspection run failed` lines unexpectedly; if both a `store=fail` line and the runner's `Inspection run
failed` line appear for one failure, the metric still counts one because only `store=fail` is matched.

### Encrypted topic: the key policy gotcha

CloudWatch alarms cannot publish to a topic encrypted with an AWS-managed key. The stack key therefore gets one
additional statement:

```yaml
- Sid: CloudWatchAlarmsToAlertTopic
  Effect: Allow
  Principal: { Service: cloudwatch.amazonaws.com }
  Action: [kms:Decrypt, kms:GenerateDataKey*]
  Resource: "*"
  Condition:
    StringEquals: { "aws:SourceAccount": !Ref AWS::AccountId }
    ArnLike: { "aws:SourceArn": !Sub "arn:${AWS::Partition}:cloudwatch:${AWS::Region}:${AWS::AccountId}:alarm:examspector-*" }
```

`Resource: "*"` is mandatory inside a key policy and refers to the key itself. The existing `IamContractTest`
pins an **exact allow-list** of wildcard statements ("the KMS root statement and the two ARN-less harness
statements"). That test is **deliberately extended** to allow this one statement by Sid, and a new negative
control proves an unscoped `cloudwatch.amazonaws.com` statement is still detected. Updating that test is part of
the change, not a workaround.

## 4. What does not change

- No Kotlin source file, handler, timeout, retry setting (`MaximumRetryAttempts: 0` stays), policy, Cedar policy,
  guardrail, harness or tool. The change is template-only plus tests, docs and demo scripts.
- The runner role is not edited by the template. The demo fault adds a deny out of band (section 5).

## 5. Fault switch for the demo (`scripts/wa-demo/fault.sh`)

Purpose: make the same failure happen on demand, before and after, with no model call.

| Property | Design |
|---|---|
| Mechanism | `aws iam put-role-policy` on `examspector-inspection-runner-role`, policy `examspector-demo-fault`, `Effect: Deny` on `bedrock-agentcore:InvokeHarness` and `bedrock-agentcore:InvokeAgentRuntime` |
| Resulting behaviour | `agent.run` throws an access error, `InspectionRunner.run` records `FAILED` (`INTERNAL`), the handler returns normally. No model call happens, so each failure costs approximately nothing |
| Direction of risk | Deny-only: it can only remove capability, never add it |
| Guards | refuses unless `DEMO_FAULT_CONFIRM=yes`; operates only on that one role and policy name; `trap` removes the policy on `EXIT`, `INT`, `TERM` and error; `status` prints `ON` or `OFF` |
| Output | never prints credentials, account id or ARN; messages are `ON`, `OFF` and counts |
| Propagation | IAM is eventually consistent; `on` polls with a bounded wait until a harmless probe shows the deny, or reports it could not confirm |
| Verified claim | By reading the code, an access error propagates to `run()`'s catch. **Task 2 proves it on the deployed stack before anything else is built.** |

The caller still cannot choose anything: the fault is an operator action on IAM, never a request field.

## 6. The before and after proof

### Metrics (read-only `measure.sh`, extended with these lines)

| Metric | Before | After |
|---|---|---|
| `AWS::CloudWatch::Alarm` | 0 | 4 |
| `AWS::SNS::Topic` | 0 | 1 |
| `AWS::Logs::MetricFilter` | 0 | 3 |
| `AWS::CloudWatch::Dashboard` | 0 | 1 (if built) |
| Application source files changed | n/a | 0 |

### Behaviour (same fault, same input, same commands)

| Step | Before | After |
|---|---|---|
| Fault on, submit one inspection | inspection `FAILED`, reason `INTERNAL` | same |
| Runner Lambda `Errors` for the window | 0 | 0 (that is the point: the new alarm uses the log metric) |
| `describe-alarms --alarm-name-prefix examspector` | none | four alarms |
| `FailedInspections` alarm | does not exist | `ALARM`, with `StateReason` naming the datapoint |
| Time from failure to `ALARM` | not applicable | measured (target within 5 minutes, not a claim) |
| Fault off, wait | n/a | alarm returns to `OK` |

## 7. The video (under 3:00, as short as the content allows; expected about 2:00)

Every terminal scene is recorded with the repo's **`transparent-demo` skill** (`record.sh`, `run.sh`, `scan.sh`, templates in `.kiro/skills/transparent-demo/`). The before and after scenes run **the same command
lines**; `record.sh` enforces this by comparing the two plans.

| Time | Scene | Content | Source |
|---|---|---|---|
| 0:00-0:12 | **S0 finding** (after-only) | Report line for F-01 and the `measure.sh` zeros, recorded in the terminal. An optional shot of the skill prompt in the Kiro chat is recorded by the owner, not by Kiro | `S0-finding.plan` |
| 0:12-0:42 | **S1 before** | `fault on`, submit, show `FAILED`, `describe-alarms` shows none, runner `Errors` is 0, `fault off` | `S1-before.plan` |
| 0:42-0:57 | **S2 change** (after-only) | Template diff summary, `sam validate --lint`, `testLocal` result, `deploy.sh` finish (idle trimmed, labelled) | `S2-change.plan` |
| 0:57-1:42 | **S3 after** | Same command lines as S1: `fault on`, submit, `FAILED`, four alarms listed, wait until `ALARM`, state reason, `fault off` | `S3-after.plan` |
| 1:42-1:50 | **S4 close** | One screen: before and after numbers, link, "next finding: F-02" | Title card from measured numbers |

Time budget rules:

- The alarm is not instant (a metric filter datapoint, then a 60 s evaluation). The wait loop prints a real clock
  and elapsed seconds, so any speed-up or trimmed idle time is visible and captioned.
- The before scene runs the **same wait command** with the same budget, so the viewer sees nothing fire in the
  same window the after scene uses.
- `scan.sh` must pass for every artefact. Commands use `--query` to print only names and states, never ARNs.
- The table is a budget, not a target to fill: a scene ends when its point is made. If the total nears 2:59, shorten S0 and S2 first, then the wait window, never the before/after commands. Hard limit 2:59.

## 8. Tests (written first, run at zero cost)

| Test | Asserts |
|---|---|
| `AlertingContractTest` (new) | four alarms exist; each has `AlarmActions` and `OKActions` to `AlertTopic`; names start with `examspector-`; `TreatMissingData` is `notBreaching`; the failed-inspections alarm reads the metric the filter publishes (same namespace and name) |
| same | the topic has `KmsMasterKeyId` set to the stack key; the email subscription is conditional and no address appears anywhere in the template |
| same | every metric filter targets the runner log group and declares no dimensions; patterns are exactly `"store=fail"`, `"store=complete"`, `"feature-unavailable"` |
| `IamContractTest` (extended) | the wildcard allow-list gains the CloudWatch key statement by Sid; the statement is scoped by `aws:SourceAccount` and `aws:SourceArn`; negative control: an unscoped `cloudwatch.amazonaws.com` statement is detected |
| `MetricFilterPatternTest` (new) | the failure pattern matches the exact line `DynamoRepairStore.fail` writes (built from the same string constants or a captured sample) and does not match `store=complete` |
| existing content-free logging property | still green; nothing new is logged |
| `sam validate --lint` | exit 0 |

The new tests are seen failing first (resources absent), then passing after the template change; that red output
is the before evidence for the contract part of the story.

## 9. Documentation and publication

- `docs/operations.md` (new, short): each alarm, what it means, first action, how to silence the fault demo.
- `docs/failure-log.md`: one entry for the reproduced silent failure, written before the fix, extended after.
- `docs/hackathon/well-architected-review/04-submission-writeup.md`: the write-up (Requirement 8).
- `docs/hackathon/well-architected-review/05-wa-review-after.md` and `evidence/after-measure.txt`.
- `docs/demo/07-wa-review-alerting-fix/`: plans, MP4s, casts, timings.
- Publication pass (Requirement 11) is a checklist only; the repository stays private until the owner decides.

## 10. Risks

| Risk | Mitigation |
|---|---|
| Alarm latency makes the video drag | Visible clock and captioned time compression; threshold period 60 s; measured value reported honestly |
| Metric filter pattern misses the line | `test-metric-filter` against a real line before deploy; unit test on the string |
| Key policy change blocks log or table access | The new statement is additive and scoped; changeset reviewed for key-policy-only update; rollback by redeploying the previous commit |
| Fault policy left on | `trap` cleanup, `status` check at scene start and end, final verification printed |
| Email address leaks | Parameter only, never in `samconfig.toml` or docs; scan before publish |
| The deployed stack differs from the repo | Requirement 5.5 check before the before-recording |
| Real failures during the demo window confuse the numbers | Use a dedicated quiet window; the datapoint count is shown |
