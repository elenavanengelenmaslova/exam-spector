#!/usr/bin/env bash
# Prerequisites_Check for the scenario runner (design.md section 6). Meant to be sourced.
# Targets bash 3.2. Makes no request, no AWS call, and never prints a credential value.
#
# Usage: prereqs_check [--record] [--mp4] [--skip-url]
#   --record    also require asciinema and agg
#   --mp4       also require ffmpeg
#   --skip-url  do not require the API base URL (used by --prereqs-only: the stack may not exist yet)
#
# Reports EVERY missing item in one report and returns 2 (EXIT_USAGE); returns 0 when all is present.
# The caller exits with the returned code. tmux and awscurl are never checked (Req 3.8).
#
# Credential check: calls sigv4_credentials_available (existence only, prints no value). It is the
# same function the signing path in sigv4.sh uses, so a pass here means the same resolution applies.
# If the function is not already defined, sigv4.sh next to this file is sourced when present.
#
# Base URL check: calls sigv4_base_url_available when sigv4.sh provides it; otherwise looks at
# PREREQS_BASE_URL, API_URL and API_BASE_URL (non-empty).
#
# The Run_Cap, Run_Timeout and Region are read from RUN_CAP, RUN_TIMEOUT and AWS_REGION /
# AWS_DEFAULT_REGION. The defaults below are PROPOSALS from design.md, pending the user's confirmation.

_PREREQS_DIR="$(cd "${BASH_SOURCE[0]%/*}" && pwd)"

PREREQS_DEFAULT_REGION="eu-west-1"
PREREQS_DEFAULT_RUN_CAP=6        # proposal
PREREQS_DEFAULT_RUN_TIMEOUT=1500 # proposal, seconds

# _prereqs_have <command>: true when the command resolves on PATH.
_prereqs_have() {
  command -v "$1" >/dev/null 2>&1
}

# _prereqs_curl_supports_sigv4: true when `curl --help all` lists --aws-sigv4 (version alone is not enough).
_prereqs_curl_supports_sigv4() {
  local help
  help="$(curl --help all 2>/dev/null)" || return 1
  case "${help}" in
    *--aws-sigv4*) return 0 ;;
    *) return 1 ;;
  esac
}

# _prereqs_credentials_ok: existence only, through the shared sigv4 resolution.
_prereqs_credentials_ok() {
  if ! declare -F sigv4_credentials_available >/dev/null 2>&1; then
    if [ -f "${_PREREQS_DIR}/sigv4.sh" ]; then
      # shellcheck source=/dev/null
      . "${_PREREQS_DIR}/sigv4.sh"
    fi
  fi
  declare -F sigv4_credentials_available >/dev/null 2>&1 || return 1
  sigv4_credentials_available >/dev/null 2>&1
}

# _prereqs_base_url_ok: the API base URL resolves from some source.
_prereqs_base_url_ok() {
  if declare -F sigv4_base_url_available >/dev/null 2>&1; then
    sigv4_base_url_available >/dev/null 2>&1
    return $?
  fi
  [ -n "${PREREQS_BASE_URL:-}${API_URL:-}${API_BASE_URL:-}" ]
}

prereqs_check() {
  local want_record=0 want_mp4=0 skip_url=0 arg
  for arg in "$@"; do
    case "${arg}" in
      --record) want_record=1 ;;
      --mp4) want_mp4=1 ;;
      --skip-url) skip_url=1 ;;
      *) printf '[usage] prereqs_check: unknown option %s\n' "${arg}" >&2; return 2 ;;
    esac
  done

  local missing="" count=0
  _prereqs_add() {
    missing="${missing}  - $1
"
    count=$((count + 1))
  }

  if ! _prereqs_have curl; then
    _prereqs_add "curl: not found"
  elif ! _prereqs_curl_supports_sigv4; then
    _prereqs_add "curl: installed, but 'curl --help all' does not list --aws-sigv4 (curl 7.75 or newer is needed)"
  fi
  _prereqs_have jq || _prereqs_add "jq: not found"
  if [ "${want_record}" -eq 1 ]; then
    _prereqs_have asciinema || _prereqs_add "asciinema: not found (needed by --record)"
    _prereqs_have agg || _prereqs_add "agg: not found (needed by --record)"
  fi
  if [ "${want_mp4}" -eq 1 ]; then
    _prereqs_have ffmpeg || _prereqs_add "ffmpeg: not found (needed by --mp4)"
  fi
  _prereqs_credentials_ok ||
    _prereqs_add "AWS credentials: not resolved (set AWS_ACCESS_KEY_ID and AWS_SECRET_ACCESS_KEY, or AWS_PROFILE)"
  if [ "${skip_url}" -eq 0 ]; then
    _prereqs_base_url_ok ||
      _prereqs_add "API base URL: not resolved (pass it as an argument, or set API_URL or API_BASE_URL, or deploy the stack)"
  fi

  local region="${AWS_REGION:-${AWS_DEFAULT_REGION:-${PREREQS_DEFAULT_REGION}}}"
  printf 'Prerequisites_Check\n'
  printf '  Region:      %s\n' "${region}"
  printf '  Run_Cap:     %s inspections\n' "${RUN_CAP:-${PREREQS_DEFAULT_RUN_CAP}}"
  printf '  Run_Timeout: %s seconds\n' "${RUN_TIMEOUT:-${PREREQS_DEFAULT_RUN_TIMEOUT}}"

  if [ "${count}" -gt 0 ]; then
    printf 'Missing prerequisites (%s):\n%s' "${count}" "${missing}"
    printf 'No request was sent.\n'
    return 2
  fi
  printf 'All prerequisites present.\n'
  return 0
}
