#!/usr/bin/env bash
# Read-only measurement of the Well-Architected findings, for the hackathon before/after.
# Makes no AWS call and changes nothing. Run it BEFORE the fix and AFTER the fix and keep both outputs.
#
#   docs/hackathon/well-architected-review/measure.sh            # print the numbers
#   docs/hackathon/well-architected-review/measure.sh > out.txt  # keep a copy
#
# Every number is a plain count over files in this repository, so anyone can re-run it.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
T="$ROOT/deployment/aws/sam/template.yaml"

count() { grep -c -E "$1" "$T" || true; }

echo "ExamSpector Well-Architected measurements"
echo "commit: $(git -C "$ROOT" rev-parse --short HEAD)  dirty files: $(git -C "$ROOT" status --porcelain | wc -l | tr -d ' ')"
echo "template.yaml lines: $(wc -l < "$T" | tr -d ' ')"
echo
echo "== F-01 alerting (OPS06-BP01, REL06-BP03, REL11-BP06)"
printf "  AWS::CloudWatch::Alarm resources ........ %s\n" "$(count 'Type: AWS::CloudWatch::Alarm')"
printf "  AWS::CloudWatch::Dashboard resources .... %s\n" "$(count 'Type: AWS::CloudWatch::Dashboard')"
printf "  AWS::SNS::Topic resources ............... %s\n" "$(count 'Type: AWS::SNS::Topic')"
echo
echo "== F-02 terminal state for async runner (REL11-BP03, OPS06-BP02, REL04-BP04, REL05-BP04)"
printf "  Lambda OnFailure/DeadLetter destinations  %s\n" "$(count 'OnFailure|DeadLetterQueue|DeadLetterConfig')"
printf "  MaximumEventAgeInSeconds settings ....... %s\n" "$(count 'MaximumEventAgeInSeconds')"
printf "  MaximumRetryAttempts settings ........... %s\n" "$(count 'MaximumRetryAttempts')"
STORE="$ROOT/software/infra/aws/agent-store/src/main/kotlin/nl/vintik/examspector/infra/aws/agentstore/DynamoRepairStore.kt"
printf "  store reads createdAt in snapshot() ..... %s\n" "$(awk '/override suspend fun snapshot/,/^    }/' "$STORE" | grep -c 'CREATED_AT' || true)"
printf "  store writes guarded by status ......... %s\n" "$(grep -c -E 'conditionExpression.*(#s|status)' "$STORE" || true)"
echo
echo "== F-03 tracing and API logs (OPS01-BP04, REL06-BP07, SEC04-BP01)"
printf "  Tracing: Active / TracingEnabled ........ %s\n" "$(count 'Tracing: Active|TracingEnabled|TracingConfig')"
printf "  API AccessLogSetting .................... %s\n" "$(count 'AccessLogSetting')"
echo
echo "== F-04 deployment safety (OPS04-BP01)"
printf "  DeploymentPreference .................... %s\n" "$(count 'DeploymentPreference')"
printf "  Functions with AutoPublishAlias ......... %s\n" "$(count 'AutoPublishAlias')"
echo
echo "== F-07 ReviewFunction role and log group (SEC03-BP01, SEC08-BP02)"
printf "  Functions in template ................... %s\n" "$(count 'Type: AWS::Serverless::Function')"
printf "  Functions with an explicit Role ......... %s\n" "$(count '^      Role: !GetAtt')"
printf "  Log groups .............................. %s\n" "$(count 'Type: AWS::Logs::LogGroup')"
printf "  Log groups with the stack KMS key ....... %s\n" "$(count 'KmsKeyId: !GetAtt StackKmsKey')"
echo
echo "== F-09 / F-10 hygiene"
printf "  Tags blocks in template ................. %s\n" "$(count '^\s+Tags:')"
printf "  Tracked build outputs under bin/ ........ %s\n" "$(git -C "$ROOT" ls-files | grep -c '/bin/' || true)"
echo
echo "== Tests (zero-cost, local)"
printf "  Kotlin test files ....................... %s\n" "$(git -C "$ROOT" ls-files | grep -v '/bin/' | grep -c -E 'src/test.*\.kt$' || true)"
