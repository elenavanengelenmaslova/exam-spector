#!/usr/bin/env bash
# Tiny shell test harness. Sources every scripts/tests/test_*.sh, then lints
# all scripts/**/*.sh when the linter is available. Exits non-zero on any failure.
# Targets bash 3.2. Makes no network or AWS calls.

TESTS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPTS_DIR="$(cd "${TESTS_DIR}/.." && pwd)"
export TESTS_DIR SCRIPTS_DIR

T_PASS=0
T_FAIL=0
T_CURRENT="(none)"

t_ok() {
  T_PASS=$((T_PASS + 1))
  printf '  ok   %s\n' "$1"
}

t_fail() {
  T_FAIL=$((T_FAIL + 1))
  printf '  FAIL %s\n' "$1" >&2
}

# t_eq <name> <expected> <actual>
t_eq() {
  if [ "$2" = "$3" ]; then
    t_ok "$1"
  else
    t_fail "$1 (expected '$2', got '$3')"
  fi
}

# t_contains <name> <haystack> <needle>
t_contains() {
  case "$2" in
    *"$3"*) t_ok "$1" ;;
    *) t_fail "$1 (missing '$3')" ;;
  esac
}

# t_not_contains <name> <haystack> <needle>
t_not_contains() {
  case "$2" in
    *"$3"*) t_fail "$1 (unexpected '$3')" ;;
    *) t_ok "$1" ;;
  esac
}

run_shellcheck() {
  if ! command -v shellcheck >/dev/null 2>&1; then
    echo "shellcheck not found: lint step NOT run"
    return 0
  fi
  local f count=0
  while IFS= read -r f; do
    count=$((count + 1))
    if shellcheck -x -P "${f%/*}" --shell=bash "${f}"; then
      t_ok "shellcheck ${f#"${SCRIPTS_DIR}"/}"
    else
      t_fail "shellcheck ${f#"${SCRIPTS_DIR}"/}"
    fi
  done < <(find "${SCRIPTS_DIR}" -name '*.sh' -type f | sort)
  echo "shellcheck checked ${count} file(s)"
}

summary() {
  echo
  echo "passed: ${T_PASS}  failed: ${T_FAIL}"
  [ "${T_FAIL}" -eq 0 ]
}

main() {
  local f
  for f in "${TESTS_DIR}"/test_*.sh; do
    [ -f "${f}" ] || continue
    T_CURRENT="${f##*/}"
    echo "== ${T_CURRENT}"
    # shellcheck source=/dev/null
    . "${f}"
  done
  echo "== shellcheck"
  run_shellcheck
  summary
}

main "$@"
