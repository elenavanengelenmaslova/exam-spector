#!/usr/bin/env bash
# Tests for scripts/lib/common.sh. Sourced by run-tests.sh.

# shellcheck source=../lib/common.sh
. "${SCRIPTS_DIR}/lib/common.sh"

t_eq "exit code constants" "0 1 2" "${EXIT_OK} ${EXIT_FAILED} ${EXIT_USAGE}"

_out="$( (die_usage "bad flag") 2>&1 )"
_rc=$?
t_eq "die_usage exits 2" "2" "${_rc}"
t_contains "die_usage message" "${_out}" "bad flag"

_out="$( (die_config "no jq") 2>&1 )"
_rc=$?
t_eq "die_config exits 2" "2" "${_rc}"
t_contains "die_config message" "${_out}" "no jq"

_out="$( (log "hello"; warn "careful") 2>&1 )"
t_contains "log prints" "${_out}" "hello"
t_contains "warn prints" "${_out}" "careful"

case "$(utc_compact)" in
  [0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9]T[0-9][0-9][0-9][0-9][0-9][0-9]Z) t_ok "utc_compact format" ;;
  *) t_fail "utc_compact format" ;;
esac

case "$(now_epoch)" in
  ''|*[!0-9]*) t_fail "now_epoch is numeric" ;;
  *) t_ok "now_epoch is numeric" ;;
esac
