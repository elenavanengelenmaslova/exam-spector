#!/usr/bin/env bash
# Raw inspection demo: shows the exact API input and the exact API output, nothing reformatted.
#
# Credentials are NOT loaded here. Load them into the environment first (outside any recording), e.g.:
#   eval "$(aws configure export-credentials --profile default --format env)"
# then:
#   scripts/demo-raw.sh scripts/demo-inspections/01-wrong-answer-key.json [more.json ...]
#
# Requests are signed by curl itself (--aws-sigv4). The printed commands show the variable NAMES, never
# their values, and shell tracing is never enabled.
set -euo pipefail

: "${AWS_ACCESS_KEY_ID:?load credentials into the environment first}"
: "${AWS_SECRET_ACCESS_KEY:?load credentials into the environment first}"
API="${API:-$(aws cloudformation describe-stacks --stack-name exam-spector --region eu-west-1 \
  --query "Stacks[0].Outputs[?OutputKey=='ApiBaseUrl'].OutputValue" --output text)}"
POLL="${POLL_SECONDS:-5}"

token_header=()
[[ -n "${AWS_SESSION_TOKEN:-}" ]] && token_header=(-H "x-amz-security-token: ${AWS_SESSION_TOKEN}")

signed_curl() {
  curl -sS "$@" --aws-sigv4 "aws:amz:eu-west-1:execute-api" \
    --user "${AWS_ACCESS_KEY_ID}:${AWS_SECRET_ACCESS_KEY}" "${token_header[@]}"
}

for file in "$@"; do
  echo "================================================================================"
  echo "INPUT  $(basename "$file")"
  echo "================================================================================"
  # Single quotes are deliberate: the printed command must show the variable NAMES, never the values.
  # shellcheck disable=SC2016,SC1003
  echo '$ curl -X POST "$API/v1/inspections" --aws-sigv4 "aws:amz:eu-west-1:execute-api" \'
  # shellcheck disable=SC2016,SC1003
  echo '    --user "$AWS_ACCESS_KEY_ID:$AWS_SECRET_ACCESS_KEY" -H "content-type: application/json" \'
  echo "    --data-binary @$file"
  echo
  jq . "$file"
  echo
  echo "--- POST response ---"
  response="$(signed_curl -w '\nHTTP %{http_code}' -X POST "$API/v1/inspections" \
    -H "content-type: application/json" --data-binary "@$file")"
  echo "$response"
  id="$(sed '$d' <<<"$response" | jq -r .inspectionId)"
  echo
  # shellcheck disable=SC2016
  echo '$ curl "$API/v1/inspections/'"$id"'" --aws-sigv4 ... (polling every '"$POLL"'s)'
  while :; do
    sleep "$POLL"
    body="$(signed_curl "$API/v1/inspections/$id")"
    status="$(jq -r .status <<<"$body")"
    echo "  status: $status"
    [[ "$status" == "COMPLETED" || "$status" == "FAILED" ]] && break
  done
  echo
  echo "--- GET response (raw JSON) ---"
  jq . <<<"$body"
  echo
done
