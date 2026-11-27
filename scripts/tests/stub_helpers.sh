#!/usr/bin/env bash
# Helpers to start and stop the loopback stub (scripts/tests/stub-api.py) from shell tests.
# Meant to be sourced. Targets bash 3.2. Local only: no AWS call is ever made.

# Variables set here are read by the sourcing test files.
# shellcheck disable=SC2034

# stub_start <rules-file>: sets STUB_PID, STUB_PORT, STUB_URL, STUB_LOG, STUB_DIR.
# Returns non-zero when the stub did not report a port.
stub_start() {
  STUB_DIR="$(mktemp -d "${TMPDIR:-/tmp}/stub.XXXXXX")"
  STUB_LOG="${STUB_DIR}/requests.log"
  STUB_PORT=""
  python3 "${TESTS_DIR}/stub-api.py" --rules "$1" --log "${STUB_LOG}" \
    >"${STUB_DIR}/stdout" 2>"${STUB_DIR}/stderr" &
  STUB_PID=$!
  local i=0
  while [ "${i}" -lt 50 ]; do
    STUB_PORT="$(head -n 1 "${STUB_DIR}/stdout" 2>/dev/null)"
    [ -n "${STUB_PORT}" ] && break
    sleep 0.1
    i=$((i + 1))
  done
  STUB_URL="http://127.0.0.1:${STUB_PORT}"
  [ -n "${STUB_PORT}" ]
}

# stub_stop: SIGTERM, wait, set STUB_EXIT to the process exit code, remove the temp dir.
stub_stop() {
  kill -TERM "${STUB_PID}" 2>/dev/null
  wait "${STUB_PID}" 2>/dev/null
  STUB_EXIT=$?
  rm -rf "${STUB_DIR}"
}
