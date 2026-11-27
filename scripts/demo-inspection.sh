#!/usr/bin/env bash
set -euo pipefail
# ExamSpector — inspection demo.
#
# Submits each inspection request to POST /v1/inspections (IAM / SigV4), polls GET /v1/inspections/{id}
# until it finishes, and prints a readable summary: the verdict, the original answer key, the proposed
# answer key, what changed and why, which evidence was cited, the re-review, and anything unresolved.
#
# Usage:
#   scripts/demo-inspection.sh                         # all files in scripts/demo-inspections/, in order
#   scripts/demo-inspection.sh scripts/demo-inspections/01-wrong-answer-key.json [...]
#   AWS_PROFILE=default scripts/demo-inspection.sh     # credentials from a named profile
#   DEMO_PAUSE=1 scripts/demo-inspection.sh            # wait for Enter between inspections (for recording)
#
# Each inspection runs the real agent on the deployed stack and costs money (model calls, AgentCore).
# Credentials never appear in output or arguments (see scripts/lib/sigv4.sh). The verdict shown is the one
# computed in Kotlin by FinalVerdictPolicy from the tool results, not the agent's own claim.
#
# Interim demo for Feature 3/4; the spec-05 scenario runner (modes, recording, result sets) supersedes it.

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib/sigv4.sh
. "${here}/lib/sigv4.sh"

POLL_SECONDS="${DEMO_POLL_SECONDS:-5}"
MAX_POLLS="${DEMO_MAX_POLLS:-120}"

files=("$@")
if [ "${#files[@]}" -eq 0 ]; then
  files=("${here}"/demo-inspections/*.json)
fi

sigv4_resolve_credentials "${AWS_PROFILE:-}"
sigv4_resolve_base_url "${API_URL:-${API_BASE_URL:-}}"

rule() { printf '%s\n' "────────────────────────────────────────────────────────────────────────"; }

for file in "${files[@]}"; do
  [ -f "${file}" ] || die_usage "no such file: ${file}"
  name="$(basename "${file}" .json)"
  rule
  printf '▶ %s\n' "${name}"
  rule
  python3 - "${file}" <<'PY'
import json, sys
q = json.load(open(sys.argv[1]))
print("Question:", q["stem"])
for o in q["options"]:
    print(f"  {'✔' if o.get('isCorrect') else ' '} {o['id']}) {o['text']}")
chunks = q.get("referenceChunks") or []
if chunks:
    print("Reference material:", ", ".join(c["chunkId"] for c in chunks))
PY

  started="$(now_epoch)"
  response="$(sigv4_request POST "${SIGV4_API_URL}/v1/inspections" "@${file}")"
  code="$(printf '%s' "${response}" | tail -n1)"
  body="$(printf '%s' "${response}" | sed '$d')"
  if [ "${code}" != "202" ]; then
    printf 'Submit failed: HTTP %s %s\n' "${code}" "${body}"
    continue
  fi
  id="$(printf '%s' "${body}" | python3 -c 'import json,sys; print(json.load(sys.stdin)["inspectionId"])')"
  printf '\nSubmitted: HTTP 202, inspection %s\n' "${id}"

  status=""
  for _ in $(seq 1 "${MAX_POLLS}"); do
    response="$(sigv4_request GET "${SIGV4_API_URL}/v1/inspections/${id}")"
    body="$(printf '%s' "${response}" | sed '$d')"
    status="$(printf '%s' "${body}" | python3 -c 'import json,sys; print(json.load(sys.stdin).get("status",""))')"
    printf '  … %s\n' "${status}"
    case "${status}" in COMPLETED|FAILED) break ;; esac
    sleep "${POLL_SECONDS}"
  done
  printf 'Finished in %ss\n\n' "$(( $(now_epoch) - started ))"

  printf '%s' "${body}" | python3 "${here}/lib/format_inspection.py"
  if [ -n "${DEMO_PAUSE:-}" ]; then
    printf '\n(press Enter for the next inspection)'
    read -r _
  fi
  printf '\n'
done
