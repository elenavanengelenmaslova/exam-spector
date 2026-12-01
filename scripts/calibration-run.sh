#!/usr/bin/env bash
# Calibration run (spec 03, task 18.7): submits each calibration question to POST /v1/inspections EXACTLY ONCE,
# polls GET /v1/inspections/{id} until COMPLETED or FAILED, and saves the exact request and the raw responses.
# Adapted from scripts/demo-raw.sh (removed 2026-12-01; see git history).
#
# PAID: every file is one real inspection on the deployed stack (agent model, review tools, AgentCore). Run it only
# after the owner has approved the cost. Nothing is retried: a POST that fails for any reason (HTTP error, timeout,
# network error) is recorded and never re-sent, so no question can run twice. Only the read-only GET is repeated.
# Questions run one at a time, so the run window holds these inspections only.
#
# Credentials are NOT loaded here. Load them into the environment first, outside any recording, e.g.:
#   eval "$(aws configure export-credentials --profile <profile> --format env)"
# then:
#   env OUT=<absolute dir outside the repo> API=<api base url> \
#     scripts/calibration-run.sh scripts/calibration-questions/CQ-*.json
#
# Environment:
#   OUT                required. Output directory OUTSIDE this repository; created if missing, must be empty.
#   API                required. API base URL including the stage, e.g. https://<api-id>.execute-api.eu-west-1.amazonaws.com/prod
#   AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY   required; AWS_SESSION_TOKEN optional.
#   POLL_SECONDS       optional, seconds between status polls (default 5).
#   MAX_WAIT_SECONDS   optional, maximum wait per inspection after the POST (default 600).
#
# Output in OUT, per question id (the file name without .json):
#   <id>.request.json  byte-for-byte copy of the file, and the exact file that is sent
#   <id>.post.json     raw POST response body
#   <id>.get.json      raw body of the last successful GET (absent when the POST failed or no GET succeeded)
#   ids.txt            tab-separated: questionId inspectionId sessionId status verdict startedUtc endedUtc
#
# Credentials reach curl as a config on stdin (curl -K -), written by the printf builtin: they never appear in
# output, in a process argument list or in a file. Shell tracing is never enabled.
set -euo pipefail

die() { printf '[calibration-run] %s\n' "$*" >&2; exit 2; }
utc() { date -u +%Y-%m-%dT%H:%M:%SZ; }
lower() { printf '%s' "$1" | tr '[:upper:]' '[:lower:]'; }

# ---------------------------------------------------------------------------------------------- preflight
# Everything below is checked before the first request, so a bad argument never costs a partial run.

command -v jq >/dev/null || die "jq is required"
command -v curl >/dev/null || die "curl is required"
curl --help all 2>/dev/null | grep -q -- '--aws-sigv4' || die "this curl has no --aws-sigv4 (curl 7.75 or later)"

: "${AWS_ACCESS_KEY_ID:?load credentials into the environment first}"
: "${AWS_SECRET_ACCESS_KEY:?load credentials into the environment first}"
: "${OUT:?set OUT to an absolute directory outside the repository}"
: "${API:?set API to the API base URL including the stage}"

POLL_SECONDS="${POLL_SECONDS:-5}"
MAX_WAIT_SECONDS="${MAX_WAIT_SECONDS:-600}"
[[ "${POLL_SECONDS}" =~ ^[1-9][0-9]*$ ]] || die "POLL_SECONDS must be a positive integer"
[[ "${MAX_WAIT_SECONDS}" =~ ^[1-9][0-9]*$ ]] || die "MAX_WAIT_SECONDS must be a positive integer"

API="${API%/}"
api_pattern='^https://[a-z0-9]+\.execute-api\.([a-z0-9-]+)\.amazonaws\.com/[A-Za-z0-9_-]+$'
[[ "${API}" =~ ${api_pattern} ]] || die "API must look like https://<api-id>.execute-api.<region>.amazonaws.com/<stage>"
REGION="${BASH_REMATCH[1]}"

[[ $# -gt 0 ]] || die "usage: env OUT=... API=... $0 <question.json> [...]"

# OUT must be absolute, free of '.' and '..' components, and outside the repository (compared physically and
# case-insensitively, since macOS volumes usually are). It is checked before anything is created.
[[ "${OUT}" = /* ]] || die "OUT must be an absolute path"
[[ "${OUT}" =~ (^|/)\.\.?(/|$) ]] && die "OUT must not contain '.' or '..' components"
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
existing="${OUT%/}"; rest=""
while [[ ! -d "${existing}" ]]; do
  rest="/$(basename "${existing}")${rest}"
  existing="$(dirname "${existing}")"
done
out_physical="$(cd "${existing}" && pwd -P)${rest}"
case "$(lower "${out_physical%/}")/" in
  "$(lower "${repo}")"/*) die "OUT is inside the repository (${repo}); choose a directory outside it" ;;
esac
if [[ -d "${OUT}" ]] && [[ -n "$(ls -A "${OUT}")" ]]; then
  die "OUT already has files; use a new, empty directory so earlier evidence is never overwritten"
fi

seen_ids=" "
for file in "$@"; do
  [[ -f "${file}" ]] || die "no such file: ${file}"
  jq -e 'type == "object"' "${file}" >/dev/null 2>&1 || die "not a JSON object: ${file}"
  qid="$(basename "${file}" .json)"
  [[ "${qid}" =~ ^[A-Za-z0-9._-]+$ ]] || die "unexpected file name: ${file}"
  case "${seen_ids}" in *" ${qid} "*) die "duplicate question id: ${qid}" ;; esac
  seen_ids="${seen_ids}${qid} "
done

mkdir -p "${OUT}"
OUT="$(cd "${OUT}" && pwd -P)"

signed_curl() { # <max-time seconds> <curl args...>
  local max_time="$1"; shift
  {
    printf 'user = "%s:%s"\n' "${AWS_ACCESS_KEY_ID}" "${AWS_SECRET_ACCESS_KEY}"
    if [[ -n "${AWS_SESSION_TOKEN:-}" ]]; then
      printf 'header = "x-amz-security-token: %s"\n' "${AWS_SESSION_TOKEN}"
    fi
  } | curl -sS -K - --aws-sigv4 "aws:amz:${REGION}:execute-api" \
      --connect-timeout 10 --max-time "${max_time}" "$@"
}

ids="${OUT}/ids.txt"
printf 'questionId\tinspectionId\tsessionId\tstatus\tverdict\tstartedUtc\tendedUtc\n' >"${ids}"
printf '[calibration-run] %s questions, region %s, output %s, started %s\n' "$#" "${REGION}" "${OUT}" "$(utc)"

submitted=0
post_failures=0
for file in "$@"; do
  qid="$(basename "${file}" .json)"
  request="${OUT}/${qid}.request.json"
  cp "${file}" "${request}"
  started="$(utc)"

  # The one and only POST for this question. No --retry, and no second attempt on any outcome.
  code="$(signed_curl 60 -o "${OUT}/${qid}.post.json" -w '%{http_code}' -X POST "${API}/v1/inspections" \
    -H 'content-type: application/json' --data-binary "@${request}")" || code="000"
  if [[ "${code}" != "202" ]]; then
    post_failures=$((post_failures + 1))
    printf '%s\t-\t-\tPOST_HTTP_%s\t-\t%s\t%s\n' "${qid}" "${code}" "${started}" "$(utc)" >>"${ids}"
    printf '  %s  POST failed (HTTP %s); not retried\n' "${qid}" "${code}"
    continue
  fi
  submitted=$((submitted + 1))
  inspection_id="$(jq -r '.inspectionId // empty' "${OUT}/${qid}.post.json" 2>/dev/null || true)"
  if [[ ! "${inspection_id}" =~ ^[A-Za-z0-9_-]{22,64}$ ]]; then
    printf '%s\t-\t-\tPOST_NO_ID\t-\t%s\t%s\n' "${qid}" "${started}" "$(utc)" >>"${ids}"
    printf '  %s  202 without a usable inspectionId; not retried\n' "${qid}"
    continue
  fi

  # Poll the read-only status endpoint until the run ends or MAX_WAIT_SECONDS passes.
  status="UNKNOWN"
  deadline=$(( $(date +%s) + MAX_WAIT_SECONDS ))
  while :; do
    sleep "${POLL_SECONDS}"
    get_code="$(signed_curl 30 -o "${OUT}/${qid}.get.json.part" -w '%{http_code}' \
      "${API}/v1/inspections/${inspection_id}")" || get_code="000"
    if [[ "${get_code}" == "200" ]]; then
      mv "${OUT}/${qid}.get.json.part" "${OUT}/${qid}.get.json"
      status="$(jq -r '.status // "UNKNOWN"' "${OUT}/${qid}.get.json" 2>/dev/null || echo UNKNOWN)"
    fi
    [[ "${status}" == "COMPLETED" || "${status}" == "FAILED" ]] && break
    if (( $(date +%s) >= deadline )); then
      status="TIMEOUT_${status}"
      break
    fi
  done
  rm -f "${OUT}/${qid}.get.json.part"

  session_id="-"; verdict="-"
  if [[ -f "${OUT}/${qid}.get.json" ]]; then
    session_id="$(jq -r '.sessionId // "-"' "${OUT}/${qid}.get.json" 2>/dev/null || echo -)"
    verdict="$(jq -r '.report.verdict // "-"' "${OUT}/${qid}.get.json" 2>/dev/null || echo -)"
  fi
  printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "${qid}" "${inspection_id}" "${session_id}" "${status}" "${verdict}" \
    "${started}" "$(utc)" >>"${ids}"
  printf '  %s  %s  %s  %s\n' "${qid}" "${inspection_id}" "${status}" "${verdict}"
done

printf '[calibration-run] finished %s: %s submitted, %s POST failures; ids in %s\n' \
  "$(utc)" "${submitted}" "${post_failures}" "${ids}"
[[ "${post_failures}" -eq 0 ]]
