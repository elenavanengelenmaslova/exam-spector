#!/usr/bin/env bash
# Transparent demo driver. Usage: run.sh <plan-file>
#
# A plan is a plain-text file, one entry per line:
#   "# text"      narration: at most ONE short line before a command, optional. Says what the NEXT command does or
#                 where to look. Never states a result.
#   any other     a shell command. Printed exactly as written, then that same text is run with `eval` in this one
#                 shell, so variables persist between lines. What is shown is what runs, by construction.
#   "@ff <cmd>"   a FAST-FORWARDED command. It is shown and run for real, a note says it is fast-forwarded, and
#                 afterwards an on-screen label gives the measured real duration. record.sh later compresses only
#                 the cast timings of that step to about 1 s. Allowed ONLY for a deploy, `aws <svc> wait ...`
#                 and `sleep N`.
#   Blank lines are ignored. There are no hidden lines and no other directives.
#
# Only simple raw commands are allowed on screen: curl, aws, jq, cat of a data file (.json/.txt), plain shell.
# No project scripts, no helper wrappers, no cat of script source. The one exception is a deploy step, which must be
# fast-forwarded and must redirect its output to a file outside the repository, visibly:
#   @ff ./deploy.sh --skip-build --yes > /tmp/demo-deploy.log 2>&1; echo "deploy exit $?"
#
# All setup happens BEFORE recording, off screen: credentials, and variables holding URLs or ids (for example API).
# Plan lines refer to them by name only. Every uppercase $NAME or ${NAME} a command uses must be set (or assigned by
# an earlier plan line, for example `ID=$(...)`), else nothing runs. Variables must never be printed.
#
# The plan and its SHA-256 are NOT shown on screen by default (they are published next to the video);
# DEMO_SHOW_PLAN=1 shows them. DEMO_PAUSE (seconds, default 1) is the pause after narration and after commands.
# DEMO_VALIDATE_ONLY=1 runs every refusal and variable check, then exits 0 without executing anything (never copy
# run.sh elsewhere to check a plan). Combine with DEMO_REQUIRE_AWS=0 to skip the credentials check.
# Exit status 3 means the plan was refused before any command ran; nothing was executed.
# A failing command is shown with its exit status and stops the demo.
set -uo pipefail
plan="${1:?usage: run.sh <plan-file>}"
[[ -f "$plan" ]] || { echo "demo-run: no such plan: $plan" >&2; exit 2; }
pause="${DEMO_PAUSE:-1}"
# Anything that could print credentials, signed headers, or the environment.
forbidden='export-credentials|printenv|(^|[;&|[:space:]])(env|set|export|declare|typeset|compgen)([;&|[:space:]]|$)|(echo|printf)[^|#]*\$\{?AWS_|\.aws/(credentials|config)|curl[^#]*[[:space:]](-v|--verbose|--trace|--trace-ascii)([[:space:]]|$)|--debug|xtrace|BASH_XTRACEFD'
# A command word that runs a script or sources a file.
cmdword='(^|[;&|(`])[[:space:]]*(bash|sh|zsh|source|\.|\./[^[:space:]]*)([[:space:]]|$)'
# Any argument that is a script or source file.
scriptarg='[^[:space:]"'"'"']+\.(sh|bash|zsh|py|js|kts?)([[:space:]"'"'"']|$)'
# The only fast-forward-able commands.
ffdeploy='^\./deploy\.sh[^;|&<>`$]* > /tmp/[^[:space:];|&<>]+ 2>&1; echo "deploy exit \$\?"$'
ffwait='^aws [a-z0-9-]+ wait [^;|&<>`]*$'
ffsleep='^sleep [0-9]+$'

# A refusal (before any command ran) prints "demo-run: refusing ..." and exits with the distinct status 3, so
# record.sh can tell "nothing was run" from a command that failed during the demo.
fail() { echo "demo-run: refusing $plan line $1: $2" >&2; exit 3; }

assigned=" "
n=0
prev_narration=0
while IFS= read -r line || [[ -n "$line" ]]; do
  n=$((n + 1))
  [[ -z "${line//[[:space:]]/}" ]] && continue
  if [[ "$line" == \#* ]]; then
    ((prev_narration == 0)) || fail "$n" "more than one narration line in a row (at most one short line per step)"
    ((${#line} <= 110)) || fail "$n" "narration is longer than 110 characters; keep it to one short line"
    prev_narration=1
    continue
  fi
  prev_narration=0
  cmd="$line"
  ff=0
  if [[ "$cmd" == "@ff "* ]]; then
    ff=1
    cmd="${cmd#@ff }"
    if ! [[ "$cmd" =~ $ffdeploy || "$cmd" =~ $ffwait || "$cmd" =~ $ffsleep ]]; then
      fail "$n" "@ff is allowed only for a deploy (./deploy.sh ... > /tmp/<file> 2>&1; echo \"deploy exit \$?\"), 'aws <svc> wait ...' or 'sleep N'"
    fi
  fi
  if [[ "$cmd" =~ $forbidden ]]; then
    fail "$n" "it could expose credentials or the environment"
  fi
  if [[ "$cmd" =~ $ffdeploy ]]; then
    ((ff == 1)) || fail "$n" "a deploy step must be fast-forwarded (start the line with '@ff ')"
  else
    if [[ "$cmd" =~ $cmdword ]]; then
      fail "$n" "wrapper scripts and shell launchers are not allowed on screen; use raw curl / aws / jq / cat commands"
    fi
    if [[ "$cmd" =~ $scriptarg ]]; then
      fail "$n" "scripts and script source are not allowed on screen; only data files (.json/.txt)"
    fi
    if [[ "$cmd" =~ ^cat[[:space:]] ]]; then
      read -ra toks <<< "$cmd"
      for t in "${toks[@]:1}"; do
        [[ "$t" == -* || "$t" =~ \.(json|txt)$ ]] || fail "$n" "cat is allowed only on data files (.json or .txt)"
      done
    fi
  fi
  # Variables: every uppercase $NAME / ${NAME} must be set already, or assigned by an earlier plan line.
  # A NAME=$(...) at the start of the line counts as assigned for the rest of that same line.
  if [[ "$cmd" =~ ^([A-Z_][A-Z0-9_]*)= ]]; then
    assigned+="${BASH_REMATCH[1]} "
  fi
  rest="$cmd"
  while [[ "$rest" =~ \$\{?([A-Z_][A-Z0-9_]*) ]]; do
    name="${BASH_REMATCH[1]}"
    if [[ -z "${!name:-}" && "$assigned" != *" $name "* ]]; then
      fail "$n" "variable $name is not set. Do the setup before recording, off screen (see the skill's setup block)"
    fi
    rest="${rest#*"${BASH_REMATCH[0]}"}"
  done
done < "$plan"

if [[ "${DEMO_REQUIRE_AWS:-1}" == "1" ]]; then
  for v in AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY; do
    [[ -n "${!v:-}" ]] || { echo "demo-run: refusing $plan: $v is not set; load credentials before recording" >&2; exit 3; }
  done
fi

if [[ "${DEMO_VALIDATE_ONLY:-0}" == "1" ]]; then
  echo "demo-run: plan OK (validate only: $n lines checked, nothing executed)"
  exit 0
fi
# Commands are shown as if pasted, never typed: the whole line at once, then a short pause, then it runs.
type_line() {
  printf '%s\n' "$1"
  sleep "${DEMO_PASTE_PAUSE:-0.6}"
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
  sleep "$pause"
}
fmt_duration() {
  local s="$1"
  if ((s >= 60)); then printf '%dm%02ds' $((s / 60)) $((s % 60)); else printf '%ds' "$s"; fi
}
# Fast-forwarded step: shown and run for real. Non-printing markers (OSC 777) bracket the run so record.sh can
# compress the cast timings of exactly this step. The measured real duration is printed on screen afterwards.
ff_and_run() {
  printf '\033[1;33m(fast-forwarded step: the command below runs for real; only its playback is sped up)\033[0m\n'
  printf '\033[1;32m$\033[0m '
  type_line "$1"
  local t0 t1 status
  t0=$(date +%s)
  printf '\033]777;demo-ff;begin\007'
  eval "$1"
  status=$?
  printf '\033]777;demo-ff;end\007'
  t1=$(date +%s)
  printf '\033[1;33m(fast-forwarded: real %s, shown in ~1 s)\033[0m\n' "$(fmt_duration $((t1 - t0)))"
  if ((status != 0)); then
    printf '\033[1;31m(exit status %d: demo stopped here)\033[0m\n' "$status"
    exit "$status"
  fi
  sleep "$pause"
}

if [[ "${DEMO_SHOW_PLAN:-0}" == "1" ]]; then
  show_and_run "cat $(printf '%q' "$plan")"
  show_and_run "shasum -a 256 $(printf '%q' "$plan")"
fi
while IFS= read -r line <&3 || [[ -n "$line" ]]; do
  [[ -z "${line//[[:space:]]/}" ]] && continue
  if [[ "$line" == \#* ]]; then
    printf '\n\033[1;36m%s\033[0m\n' "$line"
    sleep "$pause"
  elif [[ "$line" == "@ff "* ]]; then
    ff_and_run "${line#@ff }"
  else
    show_and_run "$line"
  fi
done 3< "$plan"
printf '\n\033[1;36m# End of demo\033[0m\n'
sleep "$pause"
