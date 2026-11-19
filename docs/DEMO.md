# QuestionDoctor — Raw-curl Demo Walkthrough

This is a transparent, copy-pasteable demo of the deployed IAM/SigV4 review API.
Every command shown on camera is a plain `curl` — no wrapper script. The only
sensitive things (credentials and the endpoint URL) are put into shell
**variables off camera**, so the on-camera commands are short, readable, and
never print a secret or an account id.

Flow:
1. **Off camera** — export region + temporary credentials + the endpoint URL.
2. **On camera** — one signed `curl` template, repeated for each demo question.
3. **On camera** — one unsigned `curl` that proves IAM is enforced (HTTP 403).

The demo questions live in [`scripts/demo-questions/`](../scripts/demo-questions)
— one `ReviewRequest` JSON per file, each exercising a different review dimension.
They are real **AWS Certified AI Practitioner (AIF-C01)** questions drawn from the
Examspresso set. Questions **01–03 are faithful AIF-C01 questions** copied from
that set unchanged. Questions **04 and 05 are intentionally degraded** copies of
real AIF-C01 questions — the flaw is introduced on purpose so the reviewer has
something to catch on camera (see the table below for exactly what each one is).

## Prerequisites

- The `question-doctor` stack is deployed (default region `eu-west-1`).
- `curl` with SigV4 support (`--aws-sigv4`), the AWS CLI, and `python3`
  (for pretty-printing; `jq` works too).
- You can call the API: `execute-api:Invoke` on the review endpoint.

## (a) OFF CAMERA — set up variables

Run this block **before** you start recording. It is the only step that touches
credentials or the raw endpoint, and it stays off camera. Nothing here prints a
secret value.

```bash
export AWS_REGION=eu-west-1

# Temporary creds from your default profile into the standard AWS env vars.
# (You logged in to AWS yourself; this just exports the session into the shell.)
eval "$(aws configure export-credentials --profile default --format env)"

# Discover the endpoint into a variable, so the raw URL / account id is never
# typed on camera.
export REVIEW_URL="$(aws cloudformation describe-stacks \
  --stack-name question-doctor \
  --region "$AWS_REGION" \
  --query "Stacks[0].Outputs[?OutputKey=='ReviewEndpoint'].OutputValue" \
  --output text)"
```

After this, `$AWS_ACCESS_KEY_ID`, `$AWS_SECRET_ACCESS_KEY`,
`$AWS_SESSION_TOKEN`, `$AWS_REGION`, and `$REVIEW_URL` are all set. You will only
ever reference them **by name** on camera — the shell expands them into `curl`
without echoing their values.

### Optional — cold-start warmup

SnapStart still has a first-call cost. Fire one signed request off camera so the
on-camera latencies are warm. This is the same signed command used below, just
discarding the body:

```bash
curl -s -o /dev/null --aws-sigv4 "aws:amz:$AWS_REGION:execute-api" \
     --user "$AWS_ACCESS_KEY_ID:$AWS_SECRET_ACCESS_KEY" \
     -H "x-amz-security-token: $AWS_SESSION_TOKEN" \
     -H "Content-Type: application/json" \
     -d @scripts/demo-questions/01-clean-single-aif.json \
     "$REVIEW_URL"
```

## (b) ON CAMERA — the signed review command

This is the exact command. Only variable names appear, so it is safe to show
expanded. The **only** thing that changes between questions is the `-d @...`
file path.

```bash
curl --aws-sigv4 "aws:amz:$AWS_REGION:execute-api" \
     --user "$AWS_ACCESS_KEY_ID:$AWS_SECRET_ACCESS_KEY" \
     -H "x-amz-security-token: $AWS_SESSION_TOKEN" \
     -H "Content-Type: application/json" \
     -d @scripts/demo-questions/01-clean-single-aif.json \
     "$REVIEW_URL" | python3 -m json.tool
```

> If you are using long-lived keys (no session token), omit the
> `-H "x-amz-security-token: $AWS_SESSION_TOKEN"` line.

Then run the same command for each remaining question — just change the file:

```bash
# 2) clean MULTIPLE_ANSWER (precision vs. recall, "Select TWO")
curl --aws-sigv4 "aws:amz:$AWS_REGION:execute-api" \
     --user "$AWS_ACCESS_KEY_ID:$AWS_SECRET_ACCESS_KEY" \
     -H "x-amz-security-token: $AWS_SESSION_TOKEN" \
     -H "Content-Type: application/json" \
     -d @scripts/demo-questions/02-clean-multi-aif.json \
     "$REVIEW_URL" | python3 -m json.tool

# 3) solid question WITH exam context
curl --aws-sigv4 "aws:amz:$AWS_REGION:execute-api" \
     --user "$AWS_ACCESS_KEY_ID:$AWS_SECRET_ACCESS_KEY" \
     -H "x-amz-security-token: $AWS_SESSION_TOKEN" \
     -H "Content-Type: application/json" \
     -d @scripts/demo-questions/03-with-exam-context-aif.json \
     "$REVIEW_URL" | python3 -m json.tool

# 4) intentionally flawed distractor (overlaps the correct answer)
curl --aws-sigv4 "aws:amz:$AWS_REGION:execute-api" \
     --user "$AWS_ACCESS_KEY_ID:$AWS_SECRET_ACCESS_KEY" \
     -H "x-amz-security-token: $AWS_SESSION_TOKEN" \
     -H "Content-Type: application/json" \
     -d @scripts/demo-questions/04-flawed-distractor-aif.json \
     "$REVIEW_URL" | python3 -m json.tool

# 5) intentionally too-easy (joke distractors)
curl --aws-sigv4 "aws:amz:$AWS_REGION:execute-api" \
     --user "$AWS_ACCESS_KEY_ID:$AWS_SECRET_ACCESS_KEY" \
     -H "x-amz-security-token: $AWS_SESSION_TOKEN" \
     -H "Content-Type: application/json" \
     -d @scripts/demo-questions/05-too-easy-aif.json \
     "$REVIEW_URL" | python3 -m json.tool
```

## (c) ON CAMERA — prove IAM is enforced (HTTP 403)

The same request with **no** credentials is rejected at the edge. This command
carries no secret at all, so it is fully safe to show expanded:

```bash
curl -s -o /dev/null -w '%{http_code}\n' \
     -X POST \
     -H 'Content-Type: application/json' \
     -d @scripts/demo-questions/01-clean-single-aif.json \
     "$REVIEW_URL"
```

Expected output: `403` — the API requires SigV4-signed IAM requests, so an
unsigned call never reaches the review logic.

## What to expect per question (presenter narration)

Verdicts are produced by the model, so exact wording varies, but each question
is designed to light up a specific dimension:

All five are real **AIF-C01** questions. **01–03 are faithful** (copied from the
Examspresso set unchanged). **04 and 05 are intentionally degraded** copies of real
AIF-C01 questions — the flaw in each is deliberate, so you can watch the reviewer
catch it.

| File | Format | AIF-C01 topic | Faithful or degraded | What it demonstrates | Expected signal |
|------|--------|---------------|----------------------|----------------------|-----------------|
| `01-clean-single-aif.json` | SINGLE_ANSWER, no context | FM fairness evaluation datasets (BOLD vs. RealToxicityPrompts/TREX/Gigaword) | Faithful | A clean, correct single-answer question | Mostly **PASS**; evidence basis `MODEL_KNOWLEDGE` (no context supplied) |
| `02-clean-multi-aif.json` | MULTIPLE_ANSWER (Select TWO) | Word-level precision vs. recall in QA evaluation | Faithful | A good multi-answer question with two correct statements | **PASS** / minor notes |
| `03-with-exam-context-aif.json` | SINGLE_ANSWER + full `examContext` | ML workflow components (which artifact holds the learned relationships — the trained model) | Faithful | Solid question with exam name/code, objective, and reference material | Objective-alignment + reference-support dimensions appear; evidence basis `SUPPLIED_GUIDELINES` |
| `04-flawed-distractor-aif.json` | SINGLE_ANSWER | Language-processing task selection (topic identification) | **Degraded** — one distractor ("Grouping the comments to surface the recurring themes they contain") deliberately restates the correct answer in different words, so it overlaps it | A weak/overlapping distractor undermining a single clear answer | **CONCERNS/FAIL** on answer-&-distractor-quality and clarity |
| `05-too-easy-aif.json` | SINGLE_ANSWER | ML workflow components (the trained model) | **Degraded** — real stem and correct answer, but the three distractors are replaced with obvious joke options (coffee machine, paper notebook, parking lot) | Implausible distractors make the answer obvious | Difficulty **TOO_EASY** + weak-distractor concerns |

## (d) SECURITY

- **Temporary credentials only.** `aws configure export-credentials` exports the
  session from your signed-in profile; prefer a short-lived STS session over
  long-lived IAM user keys.
- **Values are never shown.** Credentials and the endpoint live in shell
  variables set off camera. On camera they appear only as `$AWS_ACCESS_KEY_ID`,
  `$AWS_SECRET_ACCESS_KEY`, `$AWS_SESSION_TOKEN`, `$AWS_REGION`, and
  `$REVIEW_URL` — the shell expands them into `curl` without printing their
  values.
- **`x-amz-security-token`** carries a short-lived session token, not a permanent
  secret. If you authenticate with long-lived keys (no session token), omit that
  header line.
- **Account id stays off camera.** Keeping the endpoint in `$REVIEW_URL` means
  the raw URL (which contains the API id) is never typed on screen.
- **Pretty-print** with `python3 -m json.tool` (or `jq` if you prefer) so the
  `ReviewReport` is readable on camera.
- **After recording**, let the temporary credentials expire or clear them with
  `unset AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN`.
