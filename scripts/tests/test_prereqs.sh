#!/usr/bin/env bash
# Tests for scripts/lib/prereqs.sh. Sourced by run-tests.sh (uses t_eq, t_contains, ...).
# Each case runs prereqs_check in a fresh bash whose PATH is a sandbox of symlinks, so a tool is
# "missing" simply because it is not linked. No AWS call, no request is ever made.
# shellcheck source=scripts/tests/stub_helpers.sh
. "${TESTS_DIR}/stub_helpers.sh"

PREREQS_LIB="${SCRIPTS_DIR}/lib/prereqs.sh"
PREREQS_BASH="$(command -v bash)"
# `command -v true` yields a bare builtin name, so use the real binary for the symlinks.
PREREQS_TRUE="/usr/bin/true"
[ -x "${PREREQS_TRUE}" ] || PREREQS_TRUE="/bin/true"

# prereqs_sandbox <dir> <tool...>: link each tool into <dir>. "curl" gets a shim whose help lists
# --aws-sigv4 unless FAKE_CURL_NO_SIGV4 is set; the other tools link to `true`.
prereqs_sandbox() {
  local dir="$1" tool
  shift
  mkdir -p "${dir}"
  for tool in "$@"; do
    if [ "${tool}" = "curl" ]; then
      cat >"${dir}/curl" <<'EOF'
#!/bin/sh
case "$*" in
  *"--help all"*)
    if [ -z "${FAKE_CURL_NO_SIGV4:-}" ]; then echo "     --aws-sigv4 <provider1[:provider2...]> SigV4 signing"; fi
    echo "     --silent  quiet"
    ;;
  *) echo "curl 8.0.0 (shim)" ;;
esac
EOF
      chmod +x "${dir}/curl"
    else
      ln -sf "${PREREQS_TRUE}" "${dir}/${tool}"
    fi
  done
}

# prereqs_run <sandbox-dir> [prereqs_check args...]: runs the check; sets PR_OUT and PR_RC.
# CREDS=ok|none and URL=ok|none (environment) drive the stubbed shared resolution.
prereqs_run() {
  local dir="$1"
  shift
  PR_OUT="$(
    # The single-quoted program is meant for the child bash, so no expansion here.
    # shellcheck disable=SC2016
    env -i PATH="${dir}" HOME="${dir}" CREDS="${CREDS:-ok}" URL="${URL:-ok}" \
      FAKE_CURL_NO_SIGV4="${FAKE_CURL_NO_SIGV4:-}" RUN_CAP="${RUN_CAP:-}" RUN_TIMEOUT="${RUN_TIMEOUT:-}" \
      AWS_REGION="${AWS_REGION:-}" \
      "${PREREQS_BASH}" -c '
        sigv4_credentials_available() { [ "${CREDS}" = "ok" ]; }
        sigv4_base_url_available() { [ "${URL}" = "ok" ]; }
        . "$1"; shift
        prereqs_check "$@"
        exit $?
      ' _ "${PREREQS_LIB}" "$@" 2>&1
  )"
  PR_RC=$?
}

test_prereqs_all_present() {
  local d
  d="$(mktemp -d "${TMPDIR:-/tmp}/prereqs.XXXXXX")"
  prereqs_sandbox "${d}" curl jq
  prereqs_run "${d}"
  t_eq "all present: exit 0" "0" "${PR_RC}"
  t_contains "all present: says so" "${PR_OUT}" "All prerequisites present"
  rm -rf "${d}"
}

test_prereqs_each_missing_alone() {
  local d
  d="$(mktemp -d "${TMPDIR:-/tmp}/prereqs.XXXXXX")"

  prereqs_sandbox "${d}/nojq" curl
  prereqs_run "${d}/nojq"
  t_eq "jq missing: exit 2" "2" "${PR_RC}"
  t_contains "jq missing: named" "${PR_OUT}" "jq: not found"
  t_not_contains "jq missing: curl not blamed" "${PR_OUT}" "curl:"

  prereqs_sandbox "${d}/nocurl" jq
  prereqs_run "${d}/nocurl"
  t_eq "curl missing: exit 2" "2" "${PR_RC}"
  t_contains "curl missing: named" "${PR_OUT}" "curl: not found"

  prereqs_sandbox "${d}/oldcurl" curl jq
  FAKE_CURL_NO_SIGV4=1 prereqs_run "${d}/oldcurl"
  t_eq "curl without --aws-sigv4: exit 2" "2" "${PR_RC}"
  t_contains "curl without --aws-sigv4: named" "${PR_OUT}" "does not list --aws-sigv4"

  prereqs_sandbox "${d}/ok" curl jq
  CREDS=none prereqs_run "${d}/ok"
  t_eq "credentials missing: exit 2" "2" "${PR_RC}"
  t_contains "credentials missing: named" "${PR_OUT}" "AWS credentials: not resolved"

  URL=none prereqs_run "${d}/ok"
  t_eq "base URL missing: exit 2" "2" "${PR_RC}"
  t_contains "base URL missing: named" "${PR_OUT}" "API base URL: not resolved"

  URL=none prereqs_run "${d}/ok" --skip-url
  t_eq "base URL skipped by --skip-url: exit 0" "0" "${PR_RC}"
  rm -rf "${d}"
}

test_prereqs_optional_tools() {
  local d
  d="$(mktemp -d "${TMPDIR:-/tmp}/prereqs.XXXXXX")"
  prereqs_sandbox "${d}" curl jq

  prereqs_run "${d}"
  t_eq "no flags: asciinema, agg, ffmpeg not required" "0" "${PR_RC}"

  prereqs_run "${d}" --record
  t_eq "--record without asciinema and agg: exit 2" "2" "${PR_RC}"
  t_contains "--record names asciinema" "${PR_OUT}" "asciinema: not found"
  t_contains "--record names agg" "${PR_OUT}" "agg: not found"
  t_not_contains "--record does not name ffmpeg" "${PR_OUT}" "ffmpeg"

  prereqs_run "${d}" --mp4
  t_eq "--mp4 without ffmpeg: exit 2" "2" "${PR_RC}"
  t_contains "--mp4 names ffmpeg" "${PR_OUT}" "ffmpeg: not found"
  t_not_contains "--mp4 does not name asciinema" "${PR_OUT}" "asciinema"

  prereqs_sandbox "${d}" asciinema agg ffmpeg
  prereqs_run "${d}" --record --mp4
  t_eq "--record --mp4 with all tools: exit 0" "0" "${PR_RC}"

  # tmux and awscurl are never required, and never mentioned.
  prereqs_run "${d}" --record --mp4
  t_not_contains "tmux never mentioned" "${PR_OUT}" "tmux"
  t_not_contains "awscurl never mentioned" "${PR_OUT}" "awscurl"
  rm -rf "${d}"
}

test_prereqs_one_report_and_zero_requests() {
  local d count
  d="$(mktemp -d "${TMPDIR:-/tmp}/prereqs.XXXXXX")"
  mkdir -p "${d}/empty"
  if ! stub_start "${TESTS_DIR}/fixtures/stub/all-good.json"; then
    t_fail "stub started for the zero-request check"
    stub_stop
    rm -rf "${d}"
    return
  fi
  CREDS=none URL=none prereqs_run "${d}/empty" --record --mp4
  t_eq "all missing together: exit 2" "2" "${PR_RC}"
  count="$(printf '%s\n' "${PR_OUT}" | grep -c '^Missing prerequisites')"
  t_eq "all missing together: exactly one report" "1" "${count}"
  t_contains "report counts seven items" "${PR_OUT}" "Missing prerequisites (7)"
  local item
  for item in "curl: not found" "jq: not found" "asciinema: not found" "agg: not found" \
    "ffmpeg: not found" "AWS credentials" "API base URL"; do
    t_contains "report names ${item}" "${PR_OUT}" "${item}"
  done
  t_contains "report says no request was sent" "${PR_OUT}" "No request was sent"
  if [ -s "${STUB_LOG}" ]; then
    t_fail "stub request log is empty"
  else
    t_ok "stub request log is empty"
  fi
  stub_stop
  rm -rf "${d}"
}

test_prereqs_reports_settings() {
  local d
  d="$(mktemp -d "${TMPDIR:-/tmp}/prereqs.XXXXXX")"
  prereqs_sandbox "${d}" curl jq

  prereqs_run "${d}"
  t_contains "default Region printed" "${PR_OUT}" "Region:      eu-west-1"
  t_contains "default Run_Cap printed" "${PR_OUT}" "Run_Cap:     6 inspections"
  t_contains "default Run_Timeout printed" "${PR_OUT}" "Run_Timeout: 1500 seconds"

  AWS_REGION=us-east-1 RUN_CAP=3 RUN_TIMEOUT=90 prereqs_run "${d}"
  t_contains "overridden Region printed" "${PR_OUT}" "Region:      us-east-1"
  t_contains "overridden Run_Cap printed" "${PR_OUT}" "Run_Cap:     3 inspections"
  t_contains "overridden Run_Timeout printed" "${PR_OUT}" "Run_Timeout: 90 seconds"

  # The settings are also printed when something is missing.
  CREDS=none prereqs_run "${d}"
  t_contains "settings printed with failures too" "${PR_OUT}" "Run_Cap:"

  # Credentials never printed.
  AWS_SECRET_ACCESS_KEY="fake-recognisable-secret-value" prereqs_run "${d}"
  t_not_contains "no credential value in the report" "${PR_OUT}" "fake-recognisable-secret-value"
  rm -rf "${d}"
}

if command -v python3 >/dev/null 2>&1; then
  test_prereqs_all_present
  test_prereqs_each_missing_alone
  test_prereqs_optional_tools
  test_prereqs_one_report_and_zero_requests
  test_prereqs_reports_settings
else
  echo "  SKIP prereqs tests: python3 is required for the stub (a skip is not a pass)"
fi
