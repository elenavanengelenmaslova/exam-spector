# ExamSpector + the Well-Architected Review skill: making failed inspections observable

I ran the Well-Architected Review skill from the Agent Toolkit for AWS inside Kiro on my own project. It found 12 consolidated findings, one of them High: nothing alerts an operator when the workload fails. I fixed that one with a template-only change, 183 added lines and no application code, and recorded the same failure before and after. Before: no alarm, ever. After: `examspector-failed-inspections` goes to `ALARM` about 81 seconds after the failure. I then re-ran the skill: the finding dropped from High to Medium (not closed, because nobody is subscribed to the alert yet), and I list what I will do next.

## What I built

ExamSpector is a Kotlin/AWS managed agent on the Amazon Bedrock AgentCore Managed Harness. It investigates a multiple-choice exam question, proposes a complete corrected version, revalidates it, and returns a verdict computed in Kotlin, not by the agent. It is serverless: API Gateway, Lambda (ARM64, SnapStart), DynamoDB, KMS and CloudWatch.

## How I ran the review

I installed the Well-Architected Review skill (`aws-well-architected-review`, version v2) from the Agent Toolkit for AWS into Kiro, then pointed Kiro at the skill and asked it to review this project. The version I used is in the repo ([`.kiro/skills/aws-well-architected-review/`](https://github.com/elenavanengelenmaslova/exam-spector/tree/wa-review-alerting-fix/.kiro/skills/aws-well-architected-review)). Kiro activated the skill `aws-well-architected-review` by name and followed its gated steps: it fetched the live framework (7 areas, 57 questions, 261 best practices) and assessed all 261 from repository evidence only. No AWS API was called, so nothing is "verified live". The report is [`02-wa-review-report.md`](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/hackathon/well-architected-review/02-wa-review-report.md).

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

From the report: "These roll up into 12 consolidated findings (F-01 to F-12), one High." At best-practice level it counts 0 Critical, 2 High, 24 Medium, 76 Low.

## Why I fixed alerting first

F-01 was the only High finding, and observability and alerting are the foundation of any production system: if a failure raises no signal, nobody can fix it.

Observability matters here for a specific reason: the way inspections work hides their failures.

An inspection is asynchronous and involves two Lambdas. The API Lambda accepts the job with `202 Accepted` and returns an inspection id. A later status request returns `200` with the outcome in the body, for example `"status":"FAILED","failureReason":"INTERNAL"`. That `200` is correct: the status request itself succeeded, and only the job failed. Returning a server error for a successful read would make clients retry a result that will never change, and every read of a failed job would look like an API outage.

The runner Lambda does the work in the background, and it deliberately handles every failure. It records `FAILED` so the job always reaches an end state, instead of staying `RUNNING` forever, and it returns normally because a handled failure is a valid result, not a crash. Async retries are switched off on purpose, so a failed run is never repeated against the model without the caller asking. Many of these failures are expected outcomes, not crashes, such as a tool call denied by policy or an exhausted retry budget.

Both choices are right, but together they create a blind spot: no HTTP error, and Lambda `Errors` stays 0, so no standard alarm ever fires. A failed inspection stayed invisible to the operator until a user complains. You cannot fix, measure or trust what you cannot see, and an agent system needs its failures observed.

## What I changed

I updated the SAM template only:

- 3 metric filters on the runner's existing content-free log lines (`store=fail`, `store=complete`, `feature-unavailable`)
- 4 alarms: failed inspections, runner errors, runner throttles, API 5xx
- an SNS topic encrypted with the stack key, plus one scoped key-policy statement letting CloudWatch use it
- a dashboard, `examspector-operations`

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

I wrote the contract tests first and watched them fail (14 red), then made them pass with the template change. The full local suite, 1,280 tests, stays green. The filter pattern is checked against real log lines with `aws logs test-metric-filter`, and `sam validate --lint` passes.

## Before and after

**▶ Video (YouTube): [ADD YOUTUBE LINK HERE](ADD_YOUTUBE_URL_HERE)**

| | Before (`3c77c57`) | After (`2fd3b41`) |
|---|---|---|
| Alarms | 0 | 4 |
| Failed inspection noticed | never (`describe-alarms` returns `[]`) | `ALARM` about 81 s after the failure (derived from cast timestamps, plus or minus about 2 s; measured in task 8.1 via alarm history) |
| SNS action | none | "Successfully executed" on ALARM and on OK |
| Lambda `Errors` | 0 | still 0, which is the point |

In the video the inspection fails the same way both times: `"status":"FAILED","failureReason":"INTERNAL"`, HTTP 200 . After the deploy, `examspector-failed-inspections` shows `"ALARM"` and the other three `"OK"`.

Video (42.24 s, recorded live in my own shell, no driver script): [`alerting-before-after.mp4`](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/demo/07-wa-review-alerting-fix/alerting-before-after.mp4). Scene notes and the off-camera setup, including the deny-only fault policy used to fail inspections without a model call, are in that folder's [`README.md`](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/demo/07-wa-review-alerting-fix/README.md).

## Re-running the review after the fix

After the demo I ran the same skill again with the same request, this time also allowed to make read-only AWS calls (describe, list, get; nothing changed). The full report is [`05-wa-review-after.md`](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/hackathon/well-architected-review/05-wa-review-after.md).

The result: **F-01 went from High to Medium.** It is not closed, and the review says why.

| | First run | Re-run |
|---|---|---|
| High findings (best-practice level) | 2 | 0 |
| F-01 | High | Medium (residual) |
| Operational excellence score | 2.8 | 3.2 |
| Reliability score | 3.3 | 3.5 |

What the live check confirmed: the four alarms exist and are `OK`, the failed-inspections alarm moved `OK` to `ALARM` and back, and each notification action ran successfully. The topic and the key policy are as designed.

Why it is Medium and not closed:

- **Nobody receives the alert yet.** The SNS topic has no subscriber, because the email subscription is optional and I deployed without an address. The alarm fires into an empty topic.
- **Some signals still have no alarm:** policy denials, guardrail findings, Bedrock errors and latency.
- **A silent system looks healthy.** With no traffic the alarm stays `OK` by design, so there is no check that tells "quiet" from "broken".

The re-run also found things a repo-only review could not see. The deny-only fault policy I used for the demo was still attached to the runner role, so the next real inspection would have failed. I also saw that the account has no CloudTrail trail, GuardDuty, Config or Access Analyzer in this Region. Seeing the account moved the Cloud Foundations score down (2.8 to 2.3), because eight "cannot determine" rows became real gaps. That is new information, not a regression. A monthly budget and a cost anomaly monitor do exist, so the cost finding F-06 drops to Low.

### What I will do next

1. Remove the demo fault policy and confirm it is off.
2. Subscribe an address to the alert topic and confirm the email arrives.
3. Add alarms for policy denials and guardrail findings, then Bedrock errors and latency.
4. Fix F-02: an inspection can stay `RUNNING` until its TTL if the runner dies. The new alarms do not catch that.
5. Then tracing and API access logs (F-03), safe deployments using these alarms (F-04), dependency scanning (F-05), and the account baseline.

## Cost

Each demo run made no model call and cost well under USD 0.01. The four alarms cost approx. USD 0.40 per month.

## What I learned

I learned how easy and fast the review is. A single request in Kiro, and it came back with twelve useful findings across operations, reliability, security and cost. I expected observability to come up, because I knew I had not built alerting yet, but about half of the findings were things I had not expected.

Re-running the skill taught me more than the first run:

- **A fix is not done when the demo works.** The alarm fired, but the re-run showed nobody would have received it. Proving the signal and proving a person is reached are two different checks.
- **Access to the live account changes the review.** The first run saw only the repository. The second saw the deployed stack and found a leftover demo policy, a topic with no subscriber and a missing account baseline. Give the skill read-only access when you can.
- **Run it again after every fix.** The re-run moved the finding from High to Medium and said exactly what was left, which is a better to-do list than "done".
- **Be honest about the score.** One score went down because the review could finally see more. I kept it in.

Next I will work through the remaining findings, starting with the alert recipient and the runner that can die silently, and then run this skill on all my projects. 

AWSome - let's go!

## Links

- Video (YouTube): [ADD YOUTUBE LINK HERE](ADD_YOUTUBE_URL_HERE) (the same video is in the repo: [alerting-before-after.mp4](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/demo/07-wa-review-alerting-fix/alerting-before-after.mp4))
- Code: [github.com/elenavanengelenmaslova/exam-spector](https://github.com/elenavanengelenmaslova/exam-spector/tree/wa-review-alerting-fix)
- The fix: [commit 2fd3b41](https://github.com/elenavanengelenmaslova/exam-spector/commit/2fd3b413b19f997bae0e505020729805db61fc98), [template diff](https://github.com/elenavanengelenmaslova/exam-spector/compare/3c77c5747f689ca1a5772088da10e681a609dc34...2fd3b413b19f997bae0e505020729805db61fc98)
- Re-run after the fix: [05-wa-review-after.md](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/hackathon/well-architected-review/05-wa-review-after.md)
- Review report: [02-wa-review-report.md](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/hackathon/well-architected-review/02-wa-review-report.md)
- How the review was run: [01-process.md](https://github.com/elenavanengelenmaslova/exam-spector/blob/wa-review-alerting-fix/docs/hackathon/well-architected-review/01-process.md)
- The skill version used: [.kiro/skills/aws-well-architected-review](https://github.com/elenavanengelenmaslova/exam-spector/tree/wa-review-alerting-fix/.kiro/skills/aws-well-architected-review)
- Demo notes: [docs/demo/07-wa-review-alerting-fix](https://github.com/elenavanengelenmaslova/exam-spector/tree/wa-review-alerting-fix/docs/demo/07-wa-review-alerting-fix)
