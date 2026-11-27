#!/usr/bin/env bash
# Base-URL and credential resolution plus signed requests. Meant to be sourced.
# Targets bash 3.2. Never enables xtrace and never prints a credential.
#
# Precedence is copied from scripts/post-deploy-test.sh so the two agree:
#   Base URL:    argument, API_URL, API_BASE_URL, then the ApiBaseUrl output of the CloudFormation
#                stack STACK_NAME (default exam-spector) in AWS_REGION (default eu-west-1).
#                "None" and empty both mean unresolved.
#   Credentials: AWS_ACCESS_KEY_ID + AWS_SECRET_ACCESS_KEY (+ optional AWS_SESSION_TOKEN), else a
#                profile (argument or AWS_PROFILE) via `aws configure export-credentials`, else a
#                configuration error (exit 2).
# The only AWS CLI calls made are the two read-only ones above.
#
# There is deliberately no function here that sends an unsigned request.
#
# Credentials reach curl as a config on stdin (-K -), written by the printf builtin, so they never
# appear in a process argument list, in output or in a file.
# shellcheck disable=SC2034  # SIGV4_API_URL and SIG_* are read by the sourcing scripts
# shellcheck source=common.sh
. "$(dirname "${BASH_SOURCE[0]}")/common.sh"

SIGV4_API_URL=""
SIG_ACCESS_KEY_ID=""
SIG_SECRET_ACCESS_KEY=""
SIG_SESSION_TOKEN=""

# sigv4_resolve_base_url [argument-url]: sets SIGV4_API_URL (no trailing slash) or exits 2.
sigv4_resolve_base_url() {
  local url="${1:-${API_URL:-${API_BASE_URL:-}}}"
  local region="${AWS_REGION:-eu-west-1}" stack="${STACK_NAME:-exam-spector}"
  if [ -z "${url}" ]; then
    url="$(aws cloudformation describe-stacks \
      --stack-name "${stack}" \
      --region "${region}" \
      --query "Stacks[0].Outputs[?OutputKey=='ApiBaseUrl'].OutputValue" \
      --output text 2>/dev/null || true)"
  fi
  if [ -z "${url}" ] || [ "${url}" = "None" ]; then
    die_config "could not determine the API base URL: pass it as an argument, set API_URL, or set STACK_NAME to a deployed stack."
  fi
  SIGV4_API_URL="${url%/}"
}

# sigv4_resolve_credentials [profile]: fills SIG_* variables or exits 2.
sigv4_resolve_credentials() {
  local profile="${1:-${AWS_PROFILE:-}}" cred_env cred_key cred_val
  SIG_ACCESS_KEY_ID=""
  SIG_SECRET_ACCESS_KEY=""
  SIG_SESSION_TOKEN=""
  if [ -n "${AWS_ACCESS_KEY_ID:-}" ] && [ -n "${AWS_SECRET_ACCESS_KEY:-}" ]; then
    SIG_ACCESS_KEY_ID="${AWS_ACCESS_KEY_ID}"
    SIG_SECRET_ACCESS_KEY="${AWS_SECRET_ACCESS_KEY}"
    SIG_SESSION_TOKEN="${AWS_SESSION_TOKEN:-}"
  elif [ -n "${profile}" ]; then
    if ! cred_env="$(aws configure export-credentials --profile "${profile}" --format env-no-export 2>/dev/null)"; then
      die_config "could not resolve credentials for AWS profile '${profile}' (needs AWS CLI v2)."
    fi
    while IFS='=' read -r cred_key cred_val; do
      case "${cred_key}" in
        AWS_ACCESS_KEY_ID) SIG_ACCESS_KEY_ID="${cred_val}" ;;
        AWS_SECRET_ACCESS_KEY) SIG_SECRET_ACCESS_KEY="${cred_val}" ;;
        AWS_SESSION_TOKEN) SIG_SESSION_TOKEN="${cred_val}" ;;
      esac
    done <<<"${cred_env}"
    cred_env=""
    if [ -z "${SIG_ACCESS_KEY_ID}" ] || [ -z "${SIG_SECRET_ACCESS_KEY}" ]; then
      die_config "AWS profile '${profile}' did not yield usable credentials."
    fi
  else
    die_config "no AWS credentials: set AWS_ACCESS_KEY_ID and AWS_SECRET_ACCESS_KEY, or AWS_PROFILE (or pass --profile)."
  fi
}

# _sigv4_quote <value>: escape a value for a double-quoted curl config string.
_sigv4_quote() {
  local v="${1//\\/\\\\}"
  printf '%s' "${v//\"/\\\"}"
}

# sigv4_request <METHOD> <url> [body]: signed request. Prints the response body, then a final line
# holding the HTTP status. Exits 2 when credentials were not resolved, so nothing unsigned is sent.
sigv4_request() {
  local method="$1" url="$2" body="${3:-}"
  local region="${AWS_REGION:-eu-west-1}"
  if [ -z "${SIG_ACCESS_KEY_ID}" ] || [ -z "${SIG_SECRET_ACCESS_KEY}" ]; then
    die_config "refusing to send: credentials are not resolved (call sigv4_resolve_credentials first)."
  fi
  local args=(--silent --show-error --max-time 30 -K -
    --aws-sigv4 "aws:amz:${region}:execute-api"
    --header "Content-Type: application/json"
    --request "${method}"
    --write-out $'\n%{http_code}')
  if [ -n "${body}" ]; then
    args+=(--data-binary "${body}")
  fi
  {
    printf 'user = "%s:%s"\n' "$(_sigv4_quote "${SIG_ACCESS_KEY_ID}")" "$(_sigv4_quote "${SIG_SECRET_ACCESS_KEY}")"
    if [ -n "${SIG_SESSION_TOKEN}" ]; then
      printf 'header = "x-amz-security-token: %s"\n' "$(_sigv4_quote "${SIG_SESSION_TOKEN}")"
    fi
  } | curl "${args[@]}" "${url}"
}
