#!/usr/bin/env bash
# fault.sh - reversible demo fault switch for the inspection runner (spec 07, design section 5).
#
# Usage:
#   DEMO_FAULT_CONFIRM=yes scripts/wa-demo/fault.sh on
#   DEMO_FAULT_CONFIRM=yes scripts/wa-demo/fault.sh off
#   scripts/wa-demo/fault.sh status                       # prints ON or OFF only
#   DEMO_FAULT_CONFIRM=yes scripts/wa-demo/fault.sh with-fault -- <command> [args...]
#   DRY_RUN=1 ...                                         # print what would run, never call AWS
#
# What it does: puts a deny-only inline policy named examspector-demo-fault on the single role
# examspector-inspection-runner-role. The deny covers bedrock-agentcore:InvokeHarness and
# bedrock-agentcore:InvokeAgentRuntime, so the runner's harness call fails with an access error and the
# inspection ends FAILED with no model call. Deny-only: it can remove capability, never add it.
#
# Why Resource is "*" (safe): the statement is Deny-only, so it can only remove capability and can never
# grant access. It is attached to exactly one fixed role (inline, scoped by that role), covers only two
# invoke actions, and is removed by 'off' or the trap. Scoping to the harness ARN would need an extra
# runtime AWS lookup (and a stack-name assumption) for no added safety on a deny-only demo fault.
#
# Cleanup design (the choice, and why):
#   The recorded plans run `on`, submit, poll and `off` as SEPARATE command lines, so the fault has to
#   outlive the `on` process. A blanket trap-on-exit in `on` would remove the fault the moment `on`
#   returns. So:
#     1. `on` PERSISTS by design. Its trap is armed only while `on` is still working (put, then waiting
#        for propagation). If `on` is interrupted, errors, or cannot confirm the deny, the trap removes
#        the policy this invocation created. Once `on` has confirmed the deny it disarms the trap.
#     2. `off` and `status` are the cleanup and verify steps. The demo must run `off` and then `status`
#        and show OFF.
#     3. `with-fault -- <cmd>` is the safest mode: it creates the fault, runs the command, and ALWAYS
#        removes the fault on EXIT, INT, TERM and error. It refuses to start if the policy already exists.
#   Only a policy this invocation created is removed by a trap. `off` is the explicit operator removal.
#
# Guards: DEMO_FAULT_CONFIRM=yes is required for on, off and with-fault. The role and policy names are
# fixed constants (no environment override), so no other role or policy can be touched.
# Output: ON, OFF and short status words only. No credentials, account id or ARN is ever printed,
# and AWS CLI error text is discarded because it can contain an ARN.

set -Eeuo pipefail

readonly ROLE_NAME="examspector-inspection-runner-role"
readonly POLICY_NAME="examspector-demo-fault"
readonly REGION="${AWS_REGION:-${AWS_DEFAULT_REGION:-eu-west-1}}"
readonly POLL_ATTEMPTS=12
readonly POLL_SLEEP_SECONDS=5
readonly DENY_ACTIONS=("bedrock-agentcore:InvokeHarness" "bedrock-agentcore:InvokeAgentRuntime")
readonly POLICY_DOCUMENT='{"Version":"2012-10-17","Statement":[{"Sid":"DemoFaultDenyHarness","Effect":"Deny","Action":["bedrock-agentcore:InvokeHarness","bedrock-agentcore:InvokeAgentRuntime"],"Resource":"*"}]}'

DRY_RUN="${DRY_RUN:-0}"
OWNED=0   # 1 only while this invocation created the policy and a trap should undo it

say() { printf '%s\n' "$*"; }
fail() { printf 'ERROR: %s\n' "$1" >&2; exit "${2:-1}"; }
dry() { [[ "$DRY_RUN" == "1" ]]; }

require_confirm() {
  [[ "${DEMO_FAULT_CONFIRM:-}" == "yes" ]] || fail "refusing to run: set DEMO_FAULT_CONFIRM=yes" 2
}

aws_quiet() {
  # AWS error text can contain ARNs and account ids, so it is discarded.
  aws --region "$REGION" "$@" 2>/dev/null
}

policy_present() {
  # Returns 0 present, 1 absent, 3 unknown (could not query).
  local names
  names="$(aws_quiet iam list-role-policies --role-name "$ROLE_NAME" --query 'PolicyNames' --output text)" || return 3
  if [[ " ${names//$'\t'/ } " == *" $POLICY_NAME "* ]]; then return 0; fi
  return 1
}

remove_policy() {
  # Idempotent: absent is fine.
  aws_quiet iam delete-role-policy --role-name "$ROLE_NAME" --policy-name "$POLICY_NAME" >/dev/null || true
}

cleanup_owned() {
  local rc=$?
  trap - EXIT INT TERM ERR
  if [[ "$OWNED" == "1" ]]; then
    if dry; then
      say "DRY_RUN: trap would remove policy $POLICY_NAME from $ROLE_NAME"
    else
      remove_policy
      say "cleanup: fault removed"
    fi
  fi
  exit "$rc"
}

arm_trap() {
  trap cleanup_owned EXIT INT TERM ERR
}

denied_by_probe() {
  # Free, read-only: ask IAM whether the role is now denied. Role ARN is resolved but never printed.
  local role_arn decision action
  role_arn="$(aws_quiet iam get-role --role-name "$ROLE_NAME" --query 'Role.Arn' --output text)" || return 1
  for action in "${DENY_ACTIONS[@]}"; do
    decision="$(aws_quiet iam simulate-principal-policy --policy-source-arn "$role_arn" \
      --action-names "$action" --query 'EvaluationResults[0].EvalDecision' --output text)" || return 1
    [[ "$decision" == "explicitDeny" ]] || return 1
  done
  return 0
}

wait_for_deny() {
  local i
  for ((i = 1; i <= POLL_ATTEMPTS; i++)); do
    if denied_by_probe; then say "propagated after $i check(s)"; return 0; fi
    sleep "$POLL_SLEEP_SECONDS"
  done
  return 1
}

create_policy_owned() {
  # Arm the trap BEFORE the call: a put that succeeded but reported an error must still be undone.
  OWNED=1
  arm_trap
  aws_quiet iam put-role-policy --role-name "$ROLE_NAME" --policy-name "$POLICY_NAME" \
    --policy-document "$POLICY_DOCUMENT" >/dev/null || fail "could not put fault policy" 4
  wait_for_deny || fail "could not confirm the deny within $((POLL_ATTEMPTS * POLL_SLEEP_SECONDS))s; fault removed" 5
}

cmd_status() {
  if dry; then say "DRY_RUN: would list inline policies on $ROLE_NAME and print ON or OFF"; return 0; fi
  local rc=0
  policy_present || rc=$?
  case "$rc" in
    0) say "ON" ;;
    1) say "OFF" ;;
    *) fail "could not determine status (check AWS login and region)" 3 ;;
  esac
}

cmd_on() {
  require_confirm
  if dry; then
    say "DRY_RUN: would put deny-only policy $POLICY_NAME on $ROLE_NAME (region $REGION)"
    say "DRY_RUN: denied actions: ${DENY_ACTIONS[*]}"
    say "DRY_RUN: would poll up to $POLL_ATTEMPTS x ${POLL_SLEEP_SECONDS}s for the deny to propagate"
    say "DRY_RUN: trap removes the policy only if this step fails or is interrupted; on success the fault persists until 'off'"
    return 0
  fi
  local rc=0
  policy_present || rc=$?
  [[ "$rc" != "3" ]] || fail "could not query the role (check AWS login and region)" 3
  [[ "$rc" != "0" ]] || fail "fault already ON; run 'off' first" 6
  create_policy_owned
  # Confirmed: hand ownership to the operator. The fault intentionally persists until 'off'.
  OWNED=0
  trap - EXIT INT TERM ERR
  say "ON"
}

cmd_off() {
  require_confirm
  if dry; then
    say "DRY_RUN: would delete policy $POLICY_NAME from $ROLE_NAME (region $REGION), then verify it is gone"
    return 0
  fi
  remove_policy
  local rc=0
  policy_present || rc=$?
  case "$rc" in
    1) say "OFF" ;;
    0) fail "policy still present after delete" 7 ;;
    *) fail "could not verify removal (check AWS login and region)" 3 ;;
  esac
}

cmd_with_fault() {
  require_confirm
  [[ "${1:-}" == "--" ]] || fail "usage: fault.sh with-fault -- <command> [args...]" 64
  shift
  [[ $# -gt 0 ]] || fail "usage: fault.sh with-fault -- <command> [args...]" 64
  if dry; then
    say "DRY_RUN: would refuse if $POLICY_NAME already exists on $ROLE_NAME"
    say "DRY_RUN: would turn the fault ON, run the command ($# word(s)), then ALWAYS remove the fault (EXIT, INT, TERM, error)"
    return 0
  fi
  local rc=0
  policy_present || rc=$?
  [[ "$rc" != "3" ]] || fail "could not query the role (check AWS login and region)" 3
  [[ "$rc" != "0" ]] || fail "fault already ON; refusing to start (run 'off' first)" 6
  create_policy_owned
  say "ON (will be removed when the command ends)"
  # Trap stays armed; OWNED stays 1, so every exit path removes the policy.
  local cmd_rc=0
  "$@" || cmd_rc=$?
  return "$cmd_rc"
}

main() {
  local mode="${1:-}"
  [[ $# -gt 0 ]] && shift
  case "$mode" in
    on) cmd_on ;;
    off) cmd_off ;;
    status) cmd_status ;;
    with-fault) cmd_with_fault "$@" ;;
    *) fail "usage: fault.sh on|off|status|with-fault -- <command>" 64 ;;
  esac
}

main "$@"
