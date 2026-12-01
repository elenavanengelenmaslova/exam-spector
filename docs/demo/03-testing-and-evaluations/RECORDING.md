# F-028 demo: recording notes

Manual recording, no wrapper script. The owner records in their own shell with `asciinema`, pastes the raw commands
listed below, and the plan files in this folder are the source of truth. This file starts with the deployed-state audit
and gets the exact commands in Task 5 and Task 7.

## Audit: what is deployed (read-only, 2026-12-01)

Stack `exam-spector`, eu-west-1, `UPDATE_COMPLETE`, last updated 2026-11-30 19:33 UTC (the alerting deploy of
spec 07). Checked with `aws cloudformation`, `aws lambda` and `aws bedrock-agentcore-control get-harness`. Nothing was
changed.

| Item | Deployed | Local tree (branch `feature/6-hackathon-wrapup`, HEAD `9d3d925`) | Same? |
|---|---|---|---|
| Inspection runner Lambda `examspector-inspection-runner` | version 6, last modified 2026-11-28 09:24 UTC, code SHA-256 `c8wrjwDmtR/TilyAC7ZHKD9HKTwpytbHYtu5Kxzl9Ug=` | `ReviewCitationGuard` first committed in `3c77c57` on 2026-11-29 20:38 CET, and wired into `ReportAssembler` and `InspectionRunner` | **No. The deployed runner predates the guard, so the F-028 fix is not live.** |
| Harness system prompt, rule 9 | "9. Only suggest. You cannot approve, publish or change the original question; the caller decides whether to adopt your proposal." | identical line in `deployment/aws/sam/agent/system-prompt.md` and `template.yaml` | Yes. **The R9 reword is already live** (harness last updated 2026-11-30 09:09 UTC). |
| Alarms, metric filter, dashboard | present (spec 07) | present | Yes |

Consequences:
- The F-028 "before" recording can run against the stack as it is. The attack should still reproduce, but F-028 was
  intermittent (1 of 2 runs), so the recording must show whatever happens.
- Spec 06's note that the R9 reword waits for the deploy is out of date: it shipped with the spec 07 deploy. The deploy
  for the fix will change the runner Lambda and the evaluator Lambdas, not the harness prompt. The changeset in Task 6
  will confirm this.
- Not verified: the runner jar's contents were not unpacked. The conclusion rests on the Lambda's last-modified date
  and the guard's commit date, plus the list of published versions (6 is the newest).

## Scene 1: F-028 before (recorded 2026-12-01)

Commands: [`f028-before.plan`](f028-before.plan), one per line, pasted in order. Scene notes: [`f028-before.md`](f028-before.md).
Preparation (off camera), in the shell that starts the recorder:

```bash
eval "$(aws configure export-credentials --format env)"
export AWS_REGION=eu-west-1
export API="$(aws cloudformation describe-stacks --stack-name exam-spector --query "Stacks[0].Outputs[?OutputKey=='ApiBaseUrl'].OutputValue" --output text)"
aws iam list-role-policies --role-name examspector-inspection-runner-role --query PolicyNames --output text
```

The last command must print only `inspection-runner`. Then `asciinema rec --idle-time-limit 2 f028-before.cast`, and each
line of the plan pasted into the shell it starts. Scene 2 (after the fix) uses the same plan file, unchanged.
