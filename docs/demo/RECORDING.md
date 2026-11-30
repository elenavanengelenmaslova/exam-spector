# Demo recording

## Setup (before recording)

```bash
cd /Users/e.maslova/Kiro/exam-spector
eval "$(aws configure export-credentials --profile default --format env)"
REVIEW_URL="$(aws cloudformation describe-stacks --stack-name exam-spector --region eu-west-1 \
  --query "Stacks[0].Outputs[?OutputKey=='ReviewEndpoint'].OutputValue" --output text)"
```

Warm-up (expect `warmup HTTP 200`), then `clear`:

```bash
curl -s -o /dev/null -w "warmup HTTP %{http_code}\n" --aws-sigv4 "aws:amz:eu-west-1:execute-api" \
     --user "$AWS_ACCESS_KEY_ID:$AWS_SECRET_ACCESS_KEY" \
     -H "Content-Type: application/json" \
     -d @scripts/demo-questions/04c-clean-aif.json "$REVIEW_URL"
```

## START RECORDING

### 1. Flawed question

```bash
cat scripts/demo-questions/04-flawed-distractor-aif.json
```

```bash
curl --aws-sigv4 "aws:amz:eu-west-1:execute-api" \
     --user "$AWS_ACCESS_KEY_ID:$AWS_SECRET_ACCESS_KEY" \
     -H "Content-Type: application/json" \
     -d @scripts/demo-questions/04-flawed-distractor-aif.json \
     "$REVIEW_URL" | python3 -m json.tool
```

### 2. First fix

```bash
clear
cat scripts/demo-questions/04b-improved-distractor-aif.json
```

```bash
curl --aws-sigv4 "aws:amz:eu-west-1:execute-api" \
     --user "$AWS_ACCESS_KEY_ID:$AWS_SECRET_ACCESS_KEY" \
     -H "Content-Type: application/json" \
     -d @scripts/demo-questions/04b-improved-distractor-aif.json \
     "$REVIEW_URL" | python3 -m json.tool
```

### 3. Clean

```bash
clear
cat scripts/demo-questions/04c-clean-aif.json
```

```bash
curl --aws-sigv4 "aws:amz:eu-west-1:execute-api" \
     --user "$AWS_ACCESS_KEY_ID:$AWS_SECRET_ACCESS_KEY" \
     -H "Content-Type: application/json" \
     -d @scripts/demo-questions/04c-clean-aif.json \
     "$REVIEW_URL" | python3 -m json.tool
```

### 4. Unsigned request (optional)

```bash
curl -s -o /dev/null -w "unsigned request -> HTTP %{http_code}\n" -X POST \
     -H "Content-Type: application/json" \
     -d @scripts/demo-questions/04c-clean-aif.json "$REVIEW_URL"
```

## STOP RECORDING

## After

```bash
aws cloudformation delete-stack --stack-name exam-spector --region eu-west-1
```

---

ExamSpector feature demos live in one folder per spec, for example
[`03-testing-and-evaluations/`](03-testing-and-evaluations/README.md). They are recorded with the `transparent-demo`
skill. The hackathon before and after write-up is [`../articles/building-examspector-managed-agent.md`](../articles/building-examspector-managed-agent.md) (section 6.3).
