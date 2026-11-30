# Recording commands (owner, live, own zsh)

Order: prepare, record before, deploy, record after, teardown. Run from the repository root in one zsh. Keep the lid
open and power connected. Credentials are never typed on screen: they are exported in the prepare block, off camera.

> TODO (owner): this file was reconstructed from the facts you gave, not copied from your shell history. Check the
> `asciinema rec` lines and the rollback commands against what you actually ran, and fix any difference.

## 1. Prepare (off camera)

Roll back to the template with no alarms. The last command must print `0`.

```bash
git show 3c77c57:deployment/aws/sam/template.yaml > deployment/aws/sam/template.before.yaml
(cd deployment/aws/sam && sam deploy --template-file template.before.yaml)
rm deployment/aws/sam/template.before.yaml
aws cloudwatch describe-alarms --alarm-name-prefix examspector --query 'length(MetricAlarms)'
```

Export credentials and the API URL, attach the fault, wait for IAM to propagate.

```bash
eval "$(aws configure export-credentials --format env)"
export AWS_REGION=eu-west-1
export API="$(aws cloudformation describe-stacks --stack-name exam-spector --query "Stacks[0].Outputs[?OutputKey=='ApiBaseUrl'].OutputValue" --output text)"
aws iam put-role-policy --role-name examspector-inspection-runner-role --policy-name examspector-demo-fault --policy-document file://scripts/wa-demo/deny-harness.json
sleep 15
```

## 2. Record the before scene

```bash
asciinema rec --idle-time-limit 2 docs/demo/07-wa-review-alerting-fix/before.cast
```

Inside the recording, paste these two commands, then run `exit`.

```bash
ID=$(curl -sS --aws-sigv4 "aws:amz:eu-west-1:execute-api" --user "$AWS_ACCESS_KEY_ID:$AWS_SECRET_ACCESS_KEY" -H 'content-type: application/json' -X POST "$API/v1/inspections" --data-binary @scripts/demo-inspections/01-wrong-answer-key.json | jq -r .inspectionId); sleep 12; curl -sS --aws-sigv4 "aws:amz:eu-west-1:execute-api" --user "$AWS_ACCESS_KEY_ID:$AWS_SECRET_ACCESS_KEY" "$API/v1/inspections/$ID" -w '\nHTTP %{http_code}\n'
aws cloudwatch describe-alarms --alarm-name-prefix examspector --query 'MetricAlarms[].[AlarmName,StateValue]'
```

Paste the `describe-alarms` line a second time (it printed `[]` twice), then `exit`.

## 3. Deploy the fix (off camera)

```bash
./deploy.sh --skip-build --yes
aws cloudwatch describe-alarms --alarm-name-prefix examspector --query 'length(MetricAlarms)'
```

The count must print `4`. The credentials in the shell may need re-exporting if the session expired.

## 4. Record the after scene

In a second terminal, start the waiter before recording. It blocks until the alarm fires.

```bash
aws cloudwatch wait alarm-exists --alarm-names examspector-failed-inspections --state-value ALARM --region eu-west-1 && echo READY
```

In the first terminal:

```bash
asciinema rec --idle-time-limit 2 docs/demo/07-wa-review-alerting-fix/after.cast
```

Inside the recording, paste the same one-line POST, `sleep 12`, GET command as in the before scene. Then run the
waiter again, then the alarm list.

```bash
cd ~/Kiro/exam-spector
aws cloudwatch wait alarm-exists --alarm-names examspector-failed-inspections --state-value ALARM --region eu-west-1 && echo READY
aws cloudwatch describe-alarms --alarm-name-prefix examspector --query 'MetricAlarms[].[AlarmName,StateValue]'
```

Then `exit`. The `cd` line is a harmless leftover.

## 5. Teardown (always, even if a recording stopped early)

The first command errors with `NoSuchEntity` if the fault is already gone; that is fine. `list-role-policies` must show
only the inspection-runner policy.

```bash
aws iam delete-role-policy --role-name examspector-inspection-runner-role --policy-name examspector-demo-fault
aws iam list-role-policies --role-name examspector-inspection-runner-role --query 'PolicyNames' --output text
```

Never leave the stack at the rollback template. Check that `describe-alarms` shows four alarms, all `"OK"` after the
fault is off (the failed-inspections alarm clears on its own, about 6 minutes in the earlier run).

## Safety

Do not commit or share the casts without scanning them for credentials. The shell prompt in the casts shows the local
user and host name, so check that before publishing.
