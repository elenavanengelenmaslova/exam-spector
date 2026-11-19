#!/usr/bin/env bash
set -euo pipefail

# QuestionDoctor — IAM/SigV4 post-deploy smoke test
#
# Proves a deployed review API works end to end under AWS_IAM authorization:
#   1. a SigV4-signed POST to /v1/reviews returns HTTP 200 with a well-formed ReviewReport
#   2. the same POST, unsigned, returns HTTP 403 (IAM is enforced)
#
# IAM/SigV4 only — there is no API-key path and no x-api-key header.
#
# Usage:
#   scripts/post-deploy-test.sh [API_BASE_URL]
#   API_URL=https://... scripts/post-deploy-test.sh
#   AWS_PROFILE=default STACK_NAME=question-doctor ./scripts/post-deploy-test.sh
#   scripts/post-deploy-test.sh --profile <name> [API_BASE_URL]
#
# API base URL resolution (first match wins):
#   1. first positional argument
#   2. $API_URL or $API_BASE_URL
#   3. auto-discovery from the CloudFormation stack's ApiBaseUrl output
#
# Credential resolution (first match wins):
#   1. AWS_ACCESS_KEY_ID + AWS_SECRET_ACCESS_KEY (+ optional AWS_SESSION_TOKEN) in the environment.
#   2. A named AWS profile — set AWS_PROFILE, or pass --profile <name>. The script resolves the
#      profile's credentials with `aws configure export-credentials` (the sanctioned AWS CLI API,
#      v2.x), so you never export raw access keys into your shell. This is the recommended way to
#      run the test without placing long-lived keys in the environment.
#   The resolved values flow only into curl's --user / x-amz-security-token signing options; they
#   are never echoed, logged, or written to a file.
#
# Before the assertions, a best-effort cold-start warmup primes the SnapStart-restored
# environment with up to WARMUP_ATTEMPTS signed hits (default 3, WARMUP_DELAY_SECS apart,
# default 2s). The warmup never fails the script: the assertions remain the source of truth.
#
# Overridable env vars: STACK_NAME (default question-doctor), AWS_REGION (default eu-west-1),
# API_URL / API_BASE_URL, WARMUP_ATTEMPTS (default 3), WARMUP_DELAY_SECS (default 2).
#
# Exit codes: 0 all assertions passed; 1 a failed assertion; 2 a configuration problem.
#
# Privacy: this script never echoes credentials, the session token, or full request/response
# bodies. On failure it prints only the HTTP status and a short, bounded excerpt for debugging.

AWS_REGION="${AWS_REGION:-eu-west-1}"
STACK_NAME="${STACK_NAME:-question-doctor}"
REVIEW_PATH="/v1/reviews"
EXCERPT_MAX=300
WARMUP_ATTEMPTS="${WARMUP_ATTEMPTS:-3}"
WARMUP_DELAY_SECS="${WARMUP_DELAY_SECS:-2}"

# --- Parse arguments (optional --profile <name>, then a positional API base URL) ---

CLI_PROFILE=""
POSITIONAL_URL=""
while [ "$#" -gt 0 ]; do
  case "$1" in
    --profile)
      if [ "$#" -lt 2 ] || [ -z "${2:-}" ]; then
        echo "ERROR: --profile requires a profile name." >&2
        exit 2
      fi
      CLI_PROFILE="$2"
      shift 2
      ;;
    --profile=*)
      CLI_PROFILE="${1#--profile=}"
      if [ -z "$CLI_PROFILE" ]; then
        echo "ERROR: --profile requires a profile name." >&2
        exit 2
      fi
      shift
      ;;
    *)
      if [ -z "$POSITIONAL_URL" ]; then
        POSITIONAL_URL="$1"
      fi
      shift
      ;;
  esac
done

# A --profile flag sets AWS_PROFILE for the credential resolution below.
if [ -n "$CLI_PROFILE" ]; then
  AWS_PROFILE="$CLI_PROFILE"
fi

# --- Resolve the API base URL -------------------------------------------------

API_URL="${POSITIONAL_URL:-${API_URL:-${API_BASE_URL:-}}}"

if [ -z "$API_URL" ]; then
  echo "No URL supplied; discovering ApiBaseUrl from CloudFormation stack '$STACK_NAME' in $AWS_REGION..."
  API_URL="$(aws cloudformation describe-stacks \
    --stack-name "$STACK_NAME" \
    --region "$AWS_REGION" \
    --query "Stacks[0].Outputs[?OutputKey=='ApiBaseUrl'].OutputValue" \
    --output text 2>/dev/null || true)"
fi

# describe-stacks emits "None" (or empty) when the output is absent.
if [ -z "$API_URL" ] || [ "$API_URL" = "None" ]; then
  echo "ERROR: could not determine the API base URL." >&2
  echo "       Pass it as an argument, set API_URL, or set STACK_NAME to a deployed stack." >&2
  exit 2
fi

API_URL="${API_URL%/}"
REVIEW_URL="${API_URL}${REVIEW_PATH}"

# --- Resolve AWS credentials for the signed request (precedence, resolved once) ---
#
# The resolved values live only in this script's own variables (SIG_ACCESS_KEY_ID,
# SIG_SECRET_ACCESS_KEY, SIG_SESSION_TOKEN) and flow only into the curl signing options.
# They are never echoed, logged, or written to a file.
#   1. AWS_ACCESS_KEY_ID + AWS_SECRET_ACCESS_KEY already in the env -> use as-is.
#   2. else AWS_PROFILE set -> resolve via `aws configure export-credentials` (sanctioned API).
#   3. else -> configuration error (exit 2).

SIG_ACCESS_KEY_ID=""
SIG_SECRET_ACCESS_KEY=""
SIG_SESSION_TOKEN=""

if [ -n "${AWS_ACCESS_KEY_ID:-}" ] && [ -n "${AWS_SECRET_ACCESS_KEY:-}" ]; then
  # Path 1: explicit env credentials (unchanged behavior). No profile lookup.
  SIG_ACCESS_KEY_ID="$AWS_ACCESS_KEY_ID"
  SIG_SECRET_ACCESS_KEY="$AWS_SECRET_ACCESS_KEY"
  SIG_SESSION_TOKEN="${AWS_SESSION_TOKEN:-}"
elif [ -n "${AWS_PROFILE:-}" ]; then
  # Path 2: resolve the named profile via the sanctioned AWS CLI export-credentials API.
  # Capture only stdout; discard diagnostics. Never print the captured values.
  if ! CRED_ENV="$(aws configure export-credentials --profile "$AWS_PROFILE" --format env-no-export 2>/dev/null)"; then
    echo "ERROR: could not resolve credentials for AWS profile '${AWS_PROFILE}'." >&2
    echo "       Check the profile exists and your AWS CLI is v2 (supports 'configure export-credentials')." >&2
    exit 2
  fi
  # Parse KEY=VALUE lines into this script's own variables (set -u safe; no eval of untrusted shell).
  while IFS='=' read -r cred_key cred_val; do
    case "$cred_key" in
      AWS_ACCESS_KEY_ID)     SIG_ACCESS_KEY_ID="$cred_val" ;;
      AWS_SECRET_ACCESS_KEY) SIG_SECRET_ACCESS_KEY="$cred_val" ;;
      AWS_SESSION_TOKEN)     SIG_SESSION_TOKEN="$cred_val" ;;
    esac
  done <<< "$CRED_ENV"
  unset CRED_ENV
  if [ -z "$SIG_ACCESS_KEY_ID" ] || [ -z "$SIG_SECRET_ACCESS_KEY" ]; then
    echo "ERROR: AWS profile '${AWS_PROFILE}' did not yield usable credentials." >&2
    exit 2
  fi
else
  echo "ERROR: no AWS credentials for the signed test." >&2
  echo "       Set AWS_ACCESS_KEY_ID and AWS_SECRET_ACCESS_KEY, or set AWS_PROFILE (e.g. AWS_PROFILE=default)." >&2
  exit 2
fi

# --- Build the curl signing options (set -u safe; session token is conditional) ---

SIGV4_OPTS=(
  --aws-sigv4 "aws:amz:${AWS_REGION}:execute-api"
  --user "${SIG_ACCESS_KEY_ID}:${SIG_SECRET_ACCESS_KEY}"
  --header "Content-Type: application/json"
)
if [ -n "$SIG_SESSION_TOKEN" ]; then
  SIGV4_OPTS+=(--header "x-amz-security-token: ${SIG_SESSION_TOKEN}")
fi

# --- Synthetic, non-sensitive sample question (valid SINGLE_ANSWER) -----------

read -r -d '' SAMPLE_PAYLOAD <<'JSON' || true
{
  "format": "SINGLE_ANSWER",
  "stem": "Which AWS service runs code without provisioning or managing servers?",
  "options": [
    { "id": "a", "text": "Amazon EC2", "isCorrect": false, "explanation": "EC2 provides virtual servers you manage." },
    { "id": "b", "text": "AWS Lambda", "isCorrect": true, "explanation": "Lambda runs code serverlessly on demand." },
    { "id": "c", "text": "Amazon S3", "isCorrect": false, "explanation": "S3 is object storage, not compute." }
  ]
}
JSON

# --- Helpers ------------------------------------------------------------------

# Split a curl "<body>\n<http_code>" capture into HTTP_CODE and BODY globals.
parse_response() {
  local response="$1"
  HTTP_CODE="$(printf '%s' "$response" | tail -n1)"
  BODY="$(printf '%s' "$response" | sed '$d')"
}

# Print a bounded, content-free excerpt of the response body for debugging.
print_excerpt() {
  printf 'Response excerpt: %s\n' "$(printf '%s' "$BODY" | head -c "$EXCERPT_MAX")" >&2
}

# --- Cold-start warmup: prime the SnapStart-restored env (best-effort) ---------
#
# The first signed hit after a deploy can be slow or briefly 5xx while SnapStart
# restores and primes the Lambda context. Issue up to WARMUP_ATTEMPTS signed POSTs,
# WARMUP_DELAY_SECS apart, treating 200 as warm. A 403 means signing is broken
# (the assertions below will diagnose it), so we stop retrying on 403. The warmup
# never fails the script — if it never warms, we warn and proceed to the assertions.
# Logging is content-free: status code and timing only, never body or payload.

echo "Cold-start warmup -> up to ${WARMUP_ATTEMPTS} signed POST ${REVIEW_PATH} (SnapStart prime)..."
warm=0
for (( i = 1; i <= WARMUP_ATTEMPTS; i++ )); do
  warmup_response="$(curl --silent --show-error --max-time 30 \
    "${SIGV4_OPTS[@]}" \
    --request POST \
    --data "$SAMPLE_PAYLOAD" \
    --write-out $'\n%{http_code}\n%{time_total}' \
    "$REVIEW_URL" || true)"
  warmup_time="$(printf '%s' "$warmup_response" | tail -n1)"
  warmup_code="$(printf '%s' "$warmup_response" | tail -n2 | head -n1)"
  echo "warmup attempt ${i}/${WARMUP_ATTEMPTS} -> HTTP ${warmup_code}"
  if [ "$warmup_code" = "200" ]; then
    echo "Warm: first successful warmup call took ${warmup_time}s."
    warm=1
    break
  fi
  if [ "$warmup_code" = "403" ]; then
    echo "WARN: warmup got HTTP 403 (request not authorized); stopping warmup — the signed assertion below will diagnose." >&2
    break
  fi
  if [ "$i" -lt "$WARMUP_ATTEMPTS" ]; then
    sleep "$WARMUP_DELAY_SECS"
  fi
done
if [ "$warm" -ne 1 ]; then
  echo "WARN: warmup did not reach HTTP 200 in ${WARMUP_ATTEMPTS} attempts; proceeding to assertions (they are the source of truth)." >&2
fi

# --- Assertion 1: signed request returns 200 + a well-formed ReviewReport -----

echo "Signed request -> POST ${REVIEW_PATH} (expecting HTTP 200 with an assessments array)..."
signed_response="$(curl --silent --show-error --max-time 30 \
  "${SIGV4_OPTS[@]}" \
  --request POST \
  --data "$SAMPLE_PAYLOAD" \
  --write-out $'\n%{http_code}' \
  "$REVIEW_URL" || true)"
parse_response "$signed_response"

if [ "$HTTP_CODE" != "200" ]; then
  echo "FAIL: signed request expected HTTP 200, got HTTP ${HTTP_CODE}." >&2
  print_excerpt
  exit 1
fi
if ! printf '%s' "$BODY" | grep -q '"assessments"'; then
  echo "FAIL: 200 response did not contain an 'assessments' array." >&2
  print_excerpt
  exit 1
fi

# A 200 whose every assessment is an INSUFFICIENT_BASIS fail-safe is exactly what a DENIED
# Bedrock call produces (the engine fails safe per dimension). That is a green HTTP status
# hiding a broken review — so parse the body and fail if the AI review did not actually run:
# a healthy review has at least one dimension with a real, non-INSUFFICIENT_BASIS evidenceBasis.
# Content-free: we print only counts and evidenceBasis labels, never question/answer text.
if ! command -v python3 >/dev/null 2>&1; then
  echo "FAIL: python3 is required to verify the review actually ran (evidenceBasis check)." >&2
  exit 2
fi
if ! printf '%s' "$BODY" | python3 -c '
import sys, json
try:
    report = json.load(sys.stdin)
except Exception as exc:
    print("FAIL: 200 body was not valid JSON (%s)." % type(exc).__name__, file=sys.stderr)
    sys.exit(1)
assessments = report.get("assessments")
if not isinstance(assessments, list) or not assessments:
    print("FAIL: 200 body had no non-empty assessments array.", file=sys.stderr)
    sys.exit(1)
bases = [a.get("evidenceBasis") for a in assessments]
total = len(bases)
insufficient = sum(1 for b in bases if b == "INSUFFICIENT_BASIS")
print("evidenceBasis: %d/%d assessments INSUFFICIENT_BASIS." % (insufficient, total))
if insufficient == total:
    print("FAIL: all dimensions returned INSUFFICIENT_BASIS — the Bedrock review did not run "
          "(check Lambda bedrock:InvokeModel permissions / model id / region).", file=sys.stderr)
    sys.exit(1)
print("PASS: at least one dimension has a real (non-INSUFFICIENT_BASIS) evidenceBasis.")
'; then
  print_excerpt
  exit 1
fi
echo "PASS: signed request returned HTTP 200 with a well-formed ReviewReport."

# --- Assertion 2: unsigned request returns 403 (IAM enforced) -----------------

echo "Unsigned request -> POST ${REVIEW_PATH} (expecting HTTP 403, IAM enforced)..."
unsigned_response="$(curl --silent --show-error --max-time 30 \
  --header "Content-Type: application/json" \
  --request POST \
  --data "$SAMPLE_PAYLOAD" \
  --write-out $'\n%{http_code}' \
  "$REVIEW_URL" || true)"
parse_response "$unsigned_response"

if [ "$HTTP_CODE" != "403" ]; then
  echo "FAIL: IAM not enforced — unsigned request expected HTTP 403, got HTTP ${HTTP_CODE}." >&2
  exit 1
fi
echo "PASS: unsigned request returned HTTP 403 (IAM enforced)."

echo "All assertions passed."
exit 0
