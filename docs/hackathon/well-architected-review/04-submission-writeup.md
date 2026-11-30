# ExamSpector + the Well-Architected Review skill: making failed inspections observable

I ran the Well-Architected Review skill from the Agent Toolkit for AWS inside Kiro on my own project. It found 12 consolidated findings, one of them High: nothing alerts an operator when the workload fails. I fixed that one with a template-only change, 183 added lines and no application code, and recorded the same failure before and after. Before: no alarm, ever. After: `examspector-failed-inspections` goes to `ALARM` about 81 seconds after the failure.

## What I built

ExamSpector is a Kotlin/AWS managed agent on the Amazon Bedrock AgentCore Managed Harness. It investigates a multiple-choice exam question, proposes a complete corrected version, revalidates it, and returns a verdict computed in Kotlin, not by the agent. It is serverless: API Gateway, Lambda (ARM64, SnapStart), DynamoDB, KMS and CloudWatch.

## How I ran the review

Prompt: `Use the Well-Architected Review skill of Agent Toolkit to review this project.` (the wording recorded in `01-process.md`). Kiro activated the skill `aws-well-architected-review` and followed its gated steps: it fetched the live framework (7 areas, 57 questions, 261 best practices) and assessed all 261 from repository evidence only. No AWS API was called, so nothing is "verified live". The report is `02-wa-review-report.md`.

## What the review found

Every consolidated finding in the report, with severity as the report gives it (the report groups them under Critical and High, Medium and Low headings):

| ID | Finding | WA pillar and best practices | Severity |
|---|---|---|---|
| F-01 | Nothing alerts an operator when the workload fails | Operational excellence, Reliability, Security: OPS06-BP01, REL06-BP03 (High); REL11-BP06, OPS02-BP02, REL06-BP02, SEC04-BP02, REL06-BP04 (Medium) | High |
| F-02 | An inspection can stay `ACCEPTED`/`RUNNING` until its TTL if the runner dies | Reliability, Operational excellence: REL11-BP03, OPS06-BP02, REL04-BP04, REL05-BP04 | Medium |
| F-03 | No distributed tracing and no API access logs | Operational excellence, Reliability, Security: OPS01-BP04, REL06-BP07, SEC04-BP01 | Medium |
| F-04 | Deployment is manual and all-at-once | Operational excellence, Reliability: OPS03-BP01, OPS03-BP04, OPS04-BP01, OPS04-BP02, REL08-BP05 | Medium |
| F-05 | No dependency or code vulnerability scanning | Security, Cloud Foundations: SEC06-BP01, FND05-BP08, SEC11-BP03 | Medium |
| F-06 | No budget or cost anomaly monitoring on a pay-per-token agent | Cost optimization: COST01-BP01, COST02-BP03 | Medium |
| F-07 | `ReviewFunction` and its log group diverge from the repo's own rules (SAM-generated role, no KMS key on its log group) | Security: FND02-BP05, SEC03-BP01, SEC08-BP02 | Low |
| F-08 | No runbooks or playbooks | Ops / Reliability / Security: OPS05-BP01/02, SEC10-BP03, REL12-BP01 | Low |
| F-09 | No resource tags | Cost / Foundations: COST02-BP01, FND04-BP01, FND06-BP02 | Low |
| F-10 | Repo hygiene: 512 tracked `bin/` build outputs, 11 `.jqwik-database` files and a `.pyc` are committed | Ops: OPS03-BP03 | Low |
| F-11 | No reserved concurrency; async `MaximumEventAgeInSeconds` left at the 6 h default | Reliability: REL10-BP03, REL05-BP04 | Low |
| F-12 | No load, chaos or RTO/RPO statement | Reliability: REL07-BP04, REL12-BP03/04, REL13-BP01 | Low |

From the report: "These roll up into **12 consolidated findings** (F-01 to F-12), one High." At best-practice level it counts 0 Critical, 2 High, 24 Medium, 76 Low.

## Why this one

F-01 was the only High finding, so I picked it.

Observability matters here for a specific reason. An inspection is asynchronous, and the runner deliberately handles every failure: it records `FAILED` and returns normally. So the API answers HTTP 200 and Lambda `Errors` stays 0. Without a signal built for this, a failed inspection is invisible to the operator until a user complains. You cannot fix, measure or trust what you cannot see, and an agent system in particular needs its failures observed, because agent failures are routine here (`docs/failure-log.md`). An alarm on Lambda `Errors` alone would never fire.

I measured this before the fix: runner `Errors` 0, `Invocations` 1, alarms 0.

Secondary reasons, from `03-fix-candidates.md`: small blast radius, a template-only change, and a result I could measure (alarms 0 to 4).

## What I changed

Template only: `git diff --stat 3c77c57 2fd3b41` shows `deployment/aws/sam/template.yaml | 183 +`, and 0 files under `software/**/src/main`.

- 3 metric filters on the runner's existing content-free log lines (`store=fail`, `store=complete`, `feature-unavailable`)
- 4 alarms: failed inspections, runner errors, runner throttles, API 5xx
- an SNS topic encrypted with the stack key, plus one scoped key-policy statement letting CloudWatch use it (without it, alarm actions cannot publish to an encrypted topic)
- one dashboard, `examspector-operations`

```yaml
  FailedInspectionsMetricFilter:
    Type: AWS::Logs::MetricFilter
    Properties:
      LogGroupName: !Ref InspectionRunnerFunctionLogGroup
      FilterPattern: '"store=fail"'
      MetricTransformations:
        - MetricNamespace: ExamSpector
          MetricName: FailedInspections
          MetricValue: "1"
```

```yaml
  FailedInspectionsAlarm:
    Type: AWS::CloudWatch::Alarm
    DependsOn: FailedInspectionsMetricFilter
    Properties:
      AlarmName: examspector-failed-inspections
      Namespace: ExamSpector
      MetricName: FailedInspections
      Statistic: Sum
      Period: 60
      EvaluationPeriods: 1
      DatapointsToAlarm: 1
      Threshold: !Ref FailedInspectionsAlarmThreshold
      ComparisonOperator: GreaterThanOrEqualToThreshold
      TreatMissingData: notBreaching
      AlarmActions:
        - !Ref AlertTopic
      OKActions:
        - !Ref AlertTopic
```

Tests came first. `AlertingContractTest` ran red at 11 tests with 10 failed, `MetricFilterPatternTest` at 5 with 3 failed, `IamContractTest` at 32 with 1 failed (full module: 258 tests, 14 failed). After the change: 12, 5 and 32 tests, all green, and `testLocal` 1280 tests with 0 failures. I checked the filter patterns with `aws logs test-metric-filter` against real log lines, with negative controls. `sam validate --lint` exits 0.

## Before and after

| | Before (`3c77c57`) | After (`2fd3b41`) |
|---|---|---|
| Alarms | 0 | 4 |
| Failed inspection noticed | never (`describe-alarms` returns `[]`) | `ALARM` about 81 s after the failure (derived from cast timestamps, plus or minus about 2 s; measured in task 8.1 via alarm history) |
| SNS action | none | "Successfully executed" on ALARM and on OK |
| Lambda `Errors` | 0 | still 0, which is the point |

In the video the inspection fails the same way both times: `"status":"FAILED","failureReason":"INTERNAL"`, `HTTP 200` (before `XbKhiwBVIiO4QY4qkn5oPwwCz94qxtA2`, after `ooDoDojNS3KhYoKt5lElo8Of_DJOvDF1`). After the deploy, `examspector-failed-inspections` shows `"ALARM"` and the other three `"OK"`.

Video (42.24 s, recorded live in my own shell, no driver script): `docs/demo/07-wa-review-alerting-fix/alerting-before-after.mp4`. Scene notes and the off-camera setup, including the deny-only fault policy used to fail inspections without a model call, are in that folder's `README.md`.

## Cost

Estimated, not measured (see F-030 in `docs/failure-log.md`): each demo run made no model call and cost well under USD 0.01. The four alarms cost about USD 0.40 per month.

## What I learned, and the limits

- Email delivery is not tested. No subscription exists, so only publish success to the topic is evidenced.
- Finding F-02, an inspection stuck in `RUNNING` if the runner dies, is a separate gap and is still open.
- The same deploy also shipped a pending one-line change to the harness system prompt, by my decision. It is disclosed in `evidence/changeset.txt` and does not touch this scenario, which fails before any model call.
- The review used repository evidence only. The 81 s figure is derived, not read from a single timestamp.

## Links

- Video: <VIDEO_URL: owner to fill>
- Code: <REPO_URL: owner to fill>
- Template change: `git diff 3c77c57 2fd3b41 -- deployment/aws/sam/template.yaml`
- Tests: `AlertingContractTest.kt`, `MetricFilterPatternTest.kt`, `IamContractTest.kt` under `software/infra/aws/agent-orchestrator/src/test/kotlin/nl/vintik/examspector/infra/aws/agentorchestrator/contract/`
- Review and evidence: `docs/hackathon/well-architected-review/` (`02-wa-review-report.md`, `evidence/`)
- Demo folder and runbook: `docs/demo/07-wa-review-alerting-fix/`, `docs/operations.md`
