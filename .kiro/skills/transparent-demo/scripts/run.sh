#!/usr/bin/env bash
# Transparent demo driver. Usage: run.sh <plan-file>
#
# A plan is a plain-text file, one entry per line:
#   "# text"   narration. Says what the NEXT command does or where to look. Never states a result.
#   any other  a shell command. Printed exactly as written, then that same text is run with `eval` in this one
#              shell, so variables persist between lines. What is shown is what runs, by construction.
#   Blank lines are ignored. There are no hidden lines and no directives.
#
# The plan and its SHA-256 are the first thing on screen. Credentials must already be in the environment, loaded
# BEFORE the recording starts. Lines that could print credentials or the environment are refused before anything
# runs. A failing command is shown with its exit status and stops the demo.
set -uo pipefail

plan="${1:?usage: run.sh <plan-file>}"
[[ -f "$plan" ]] || { echo "demo-run: no such plan: $plan" >&2; exit 2; }

# Anything that could print credentials, signed headers, or the environment.
FORBIDDEN='export-credentials|printenv|(^|[;&|[:space:]])(env|set|export|declare|typeset|compgen)([;&|[:space:]]|$)|(echo|printf)[^|#]*\$\{?AWS_|\.aws/(credentials|config)|curl[^#]*[[:space:]](-v|--verbose|--trace|--trace-ascii)([[:space:]]|$)|--debug|xtrace|BASH_XTRACEFD'

n=0
while IFS= read -r line || [[ -n "$line" ]]; do
  n=$((n + 1))
  [[ -z "${line//[[:space:]]/}" || "$line" == \#* ]] && continue
  if [[ "$line" =~ $FORBIDDEN ]]; then
    echo "demo-run: refusing $plan line $n: it could expose credentials or the environment" >&2
    exit 2
  fi
done < "$plan"

if [[ "${DEMO_REQUIRE_AWS:-1}" == "1" ]]; then
  for v in AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY; do
    [[ -n "${!v:-}" ]] || { echo "demo-run: $v is not set; load credentials before recording" >&2; exit 2; }
  done
fi

type_line() {
  local s="$1" i
  for ((i = 0; i < ${#s}; i++)); do printf '%s' "${s:i:1}"; sleep 0.015; done
  printf '\n'
}

show_and_run() {
  printf '\033[1;32m$\033[0m '
  type_line "$1"
  eval "$1"
  local status=$?
  if ((status != 0)); then
    printf '\033[1;31m(exit status %d: demo stopped here)\033[0m\n' "$status"
    exit "$status"
  fi
  sleep 2
}

show_and_run "cat $(printf '%q' "$plan")"
show_and_run "shasum -a 256 $(printf '%q' "$plan")"

while IFS= read -r line <&3 || [[ -n "$line" ]]; do
  [[ -z "${line//[[:space:]]/}" ]] && continue
  if [[ "$line" == \#* ]]; then
    printf '\n\033[1;36m%s\033[0m\n' "$line"
    sleep 2
  else
    show_and_run "$line"
  fi
done 3< "$plan"

printf '\n\033[1;36m# End of plan %s\033[0m\n' "$plan"
sleep 3
