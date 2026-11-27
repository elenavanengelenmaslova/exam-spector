#!/usr/bin/env bash
# Tests for scripts/lib/sigv4.sh. Sourced by run-tests.sh. No real AWS call: `aws` is a PATH shim.
# shellcheck source=stub_helpers.sh
# shellcheck disable=SC2016  # single quotes are intentional: the text runs in a child shell
. "${TESTS_DIR}/stub_helpers.sh"

SIGV4_LIB="${SCRIPTS_DIR}/lib/sigv4.sh"
SIGV4_FAKE_SECRET="FAKESECRETzzQ9xK7recognisable"
SIGV4_FAKE_TOKEN="FAKETOKENzzQ9xK7recognisable"

# sigv4_make_shims <dir> <stack-output> <profile-credentials-or-FAIL>: writes an `aws` shim.
sigv4_make_shims() {
  mkdir -p "$1"
  cat >"$1/aws" <<EOF
#!/usr/bin/env bash
case "\$1 \$2" in
  "cloudformation describe-stacks") printf '%s\n' '$2'; exit 0 ;;
  "configure export-credentials")
    if [ '$3' = FAIL ]; then exit 1; fi
    printf 'AWS_ACCESS_KEY_ID=AKIAPROFILE\nAWS_SECRET_ACCESS_KEY=%s\nAWS_SESSION_TOKEN=%s\n' '${SIGV4_FAKE_SECRET}' '${SIGV4_FAKE_TOKEN}'
    exit 0 ;;
esac
exit 1
EOF
  chmod +x "$1/aws"
}

# sigv4_run <shim-dir> <script>: runs script in a clean subshell with the shim first on PATH and no
# AWS variables; prints "<stdout>|rc=<n>".
sigv4_run() {
  local out rc
  out="$(env -u AWS_ACCESS_KEY_ID -u AWS_SECRET_ACCESS_KEY -u AWS_SESSION_TOKEN -u AWS_PROFILE \
    -u API_URL -u API_BASE_URL PATH="$1:${PATH}" bash -c ". '${SIGV4_LIB}'; $2" 2>/dev/null)"
  rc=$?
  printf '%s|rc=%s' "${out}" "${rc}"
}

test_sigv4_base_url_precedence() {
  local d
  d="$(mktemp -d "${TMPDIR:-/tmp}/sigv4.XXXXXX")"
  sigv4_make_shims "${d}" "https://stack.example.test/prod/" FAIL
  t_eq "base URL: argument wins" "https://arg.example.test|rc=0" \
    "$(sigv4_run "${d}" 'API_URL=https://u.example.test API_BASE_URL=https://b.example.test; sigv4_resolve_base_url https://arg.example.test/; printf %s "$SIGV4_API_URL"')"
  t_eq "base URL: API_URL beats API_BASE_URL" "https://u.example.test|rc=0" \
    "$(sigv4_run "${d}" 'API_URL=https://u.example.test API_BASE_URL=https://b.example.test; sigv4_resolve_base_url; printf %s "$SIGV4_API_URL"')"
  t_eq "base URL: API_BASE_URL beats the stack" "https://b.example.test|rc=0" \
    "$(sigv4_run "${d}" 'API_BASE_URL=https://b.example.test; sigv4_resolve_base_url; printf %s "$SIGV4_API_URL"')"
  t_eq "base URL: stack output used last, trailing slash stripped" "https://stack.example.test/prod|rc=0" \
    "$(sigv4_run "${d}" 'sigv4_resolve_base_url; printf %s "$SIGV4_API_URL"')"
  sigv4_make_shims "${d}" "None" FAIL
  t_eq "base URL: None is unresolved (exit 2)" "|rc=2" "$(sigv4_run "${d}" 'sigv4_resolve_base_url')"
  sigv4_make_shims "${d}" "" FAIL
  t_eq "base URL: empty is unresolved (exit 2)" "|rc=2" "$(sigv4_run "${d}" 'sigv4_resolve_base_url')"
  rm -rf "${d}"
}

test_sigv4_credential_precedence() {
  local d
  d="$(mktemp -d "${TMPDIR:-/tmp}/sigv4.XXXXXX")"
  sigv4_make_shims "${d}" "x" ok
  t_eq "credentials: env pair wins over a profile" "AKIAENV:envsecret:envtoken|rc=0" \
    "$(sigv4_run "${d}" 'AWS_ACCESS_KEY_ID=AKIAENV AWS_SECRET_ACCESS_KEY=envsecret AWS_SESSION_TOKEN=envtoken AWS_PROFILE=p; sigv4_resolve_credentials; printf %s "$SIG_ACCESS_KEY_ID:$SIG_SECRET_ACCESS_KEY:$SIG_SESSION_TOKEN"')"
  t_eq "credentials: profile through export-credentials" "AKIAPROFILE:${SIGV4_FAKE_SECRET}:${SIGV4_FAKE_TOKEN}|rc=0" \
    "$(sigv4_run "${d}" 'sigv4_resolve_credentials someprofile; printf %s "$SIG_ACCESS_KEY_ID:$SIG_SECRET_ACCESS_KEY:$SIG_SESSION_TOKEN"')"
  t_eq "credentials: AWS_PROFILE is honoured" "AKIAPROFILE|rc=0" \
    "$(sigv4_run "${d}" 'AWS_PROFILE=p; sigv4_resolve_credentials; printf %s "$SIG_ACCESS_KEY_ID"')"
  t_eq "credentials: none is a configuration error (exit 2)" "|rc=2" "$(sigv4_run "${d}" 'sigv4_resolve_credentials')"
  sigv4_make_shims "${d}" "x" FAIL
  t_eq "credentials: failing profile is a configuration error (exit 2)" "|rc=2" \
    "$(sigv4_run "${d}" 'sigv4_resolve_credentials p')"
  rm -rf "${d}"
}

test_sigv4_signed_and_unsigned() {
  local d out log
  d="$(mktemp -d "${TMPDIR:-/tmp}/sigv4.XXXXXX")"
  sigv4_make_shims "${d}" "x" FAIL
  if ! stub_start "${TESTS_DIR}/fixtures/stub/all-good.json"; then
    t_fail "stub started"
    stub_stop
    rm -rf "${d}"
    return
  fi
  # Unsigned never leaves the library: no credentials resolved means exit 2 and an empty stub log.
  out="$(sigv4_run "${d}" "sigv4_request POST '${STUB_URL}/v1/inspections' '{}'")"
  t_eq "unsigned request is refused (exit 2)" "|rc=2" "${out}"
  t_eq "unsigned request sent nothing" "0" "$(wc -l <"${STUB_LOG}" | tr -d ' ')"

  # Signed request, with a recognisable fake secret and token in the environment.
  local stdout stderr
  stdout="${STUB_DIR}/out.txt"
  stderr="${STUB_DIR}/err.txt"
  env -u AWS_PROFILE AWS_ACCESS_KEY_ID=AKIAFAKE AWS_SECRET_ACCESS_KEY="${SIGV4_FAKE_SECRET}" \
    AWS_SESSION_TOKEN="${SIGV4_FAKE_TOKEN}" PATH="${d}:${PATH}" \
    bash -c ". '${SIGV4_LIB}'; sigv4_resolve_credentials; sigv4_request POST '${STUB_URL}/v1/inspections' '{\"stem\":\"s\",\"format\":\"SINGLE_ANSWER\",\"options\":[]}'" \
    >"${stdout}" 2>"${stderr}"
  t_eq "signed request is accepted (202)" "202" "$(tail -n 1 "${stdout}")"
  log="$(cat "${STUB_LOG}")"
  t_contains "stub logged the signed POST as 202" "${log}" "POST /v1/inspections 202"
  t_not_contains "stub never saw an unsigned POST" "${log}" "POST /v1/inspections 403"
  t_contains "stub saw an Authorization header name" "${log}" "authorization"
  t_not_contains "secret not in stdout" "$(cat "${stdout}")" "${SIGV4_FAKE_SECRET}"
  t_not_contains "secret not in stderr" "$(cat "${stderr}")" "${SIGV4_FAKE_SECRET}"
  t_not_contains "secret not in request log" "${log}" "${SIGV4_FAKE_SECRET}"
  t_not_contains "token not in stdout" "$(cat "${stdout}")" "${SIGV4_FAKE_TOKEN}"
  t_not_contains "token not in stderr" "$(cat "${stderr}")" "${SIGV4_FAKE_TOKEN}"
  t_not_contains "token not in request log" "${log}" "${SIGV4_FAKE_TOKEN}"
  stub_stop
  rm -rf "${d}"
}

test_sigv4_no_credentials_on_command_line() {
  local code
  # Only code lines: the library passes credentials through `-K -`, never a user option.
  code="$(grep -v '^[[:space:]]*#' "${SIGV4_LIB}")"
  t_not_contains "library has no --user option" "${code}" "--user"
  t_contains "library reads curl config from stdin" "${code}" "-K -"
}

test_sigv4_parity_with_post_deploy_script() {
  local d rc_old rc_new
  d="$(mktemp -d "${TMPDIR:-/tmp}/sigv4.XXXXXX")"
  # The aws shim fails, and the URL is given, so the old script stops at its credential error
  # before any request. It is never pointed at a server.
  sigv4_make_shims "${d}" "x" FAIL
  env -u AWS_ACCESS_KEY_ID -u AWS_SECRET_ACCESS_KEY -u AWS_SESSION_TOKEN -u AWS_PROFILE \
    PATH="${d}:${PATH}" bash "${SCRIPTS_DIR}/post-deploy-test.sh" "http://127.0.0.1:9" >/dev/null 2>&1
  rc_old=$?
  rc_new="$(sigv4_run "${d}" 'sigv4_resolve_base_url http://127.0.0.1:9; sigv4_resolve_credentials')"
  t_eq "post-deploy-test.sh exits 2 with no credentials" "2" "${rc_old}"
  t_eq "sigv4.sh exits 2 with no credentials" "|rc=2" "${rc_new}"
  rm -rf "${d}"
}

test_sigv4_base_url_precedence
test_sigv4_credential_precedence
test_sigv4_signed_and_unsigned
test_sigv4_no_credentials_on_command_line
test_sigv4_parity_with_post_deploy_script
