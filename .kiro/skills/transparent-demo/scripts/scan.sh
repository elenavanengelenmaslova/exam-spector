#!/usr/bin/env bash
# Secret scan for demo artefacts. Usage: scan.sh <file>...
#
# Fails (exit 1) if any file contains:
#   - the LITERAL value of a credential currently in the environment (the strongest check: the real secret, not a
#     pattern for it), and the AWS account id of the current caller;
#   - an AWS access key id pattern (AKIA..., ASIA...), "aws_secret_access_key", a credential assignment
#     (AWS_SECRET_ACCESS_KEY=..., AWS_SESSION_TOKEN=...), an Authorization: AWS4-HMAC header, an X-Amz-Signature
#     or x-amz-security-token value, a private key block, an ARN, or an API Gateway / Lambda URL host.
# It prints only the check name and the count, never the matched text or the secret.
set -uo pipefail
(($# > 0)) || { echo "usage: scan.sh <file>..." >&2; exit 2; }

fail=0
check() { # name, grep mode (-E or -F), pattern
  local name="$1" mode="$2" pattern="$3" count=0 f c
  [[ -n "$pattern" ]] || { printf '%-44s %s\n' "$name" "skipped (not set)"; return; }
  for f in "${@:4}"; do
    c=$(grep -c "$mode" -- "$pattern" "$f" 2>/dev/null || true)
    count=$((count + ${c:-0}))
  done
  printf '%-44s %s\n' "$name" "$count"
  ((count == 0)) || fail=1
}

files=("$@")
check "literal AWS_SECRET_ACCESS_KEY value" -F "${AWS_SECRET_ACCESS_KEY:-}" "${files[@]}"
check "literal AWS_SESSION_TOKEN value" -F "${AWS_SESSION_TOKEN:-}" "${files[@]}"
check "literal AWS_ACCESS_KEY_ID value" -F "${AWS_ACCESS_KEY_ID:-}" "${files[@]}"
acct="$(aws sts get-caller-identity --query Account --output text 2>/dev/null || true)"
check "literal account id of the caller" -F "$acct" "${files[@]}"
check "access key id pattern (AKIA/ASIA)" -E '(AKIA|ASIA)[0-9A-Z]{16}' "${files[@]}"
# The credentials-file form (`aws_secret_access_key = <value>`). The variable NAME `$AWS_SECRET_ACCESS_KEY` in a
# visible command is expected and is not a leak; leaked values are caught by the literal-value checks above.
check "credentials-file secret line" -E 'aws_secret_access_key[[:space:]]*[=:][[:space:]]*[^[:space:]"$]' "${files[@]}"
check "credential assignment" -E '(AWS_SECRET_ACCESS_KEY|AWS_SESSION_TOKEN|AWS_ACCESS_KEY_ID)=[^"$[:space:]]' "${files[@]}"
check "SigV4 Authorization header" -E 'AWS4-HMAC-SHA256 Credential=' "${files[@]}"
check "signature or security token value" -E '(X-Amz-Signature|x-amz-security-token)[=:][[:space:]]*[A-Za-z0-9%/+]{16,}' "${files[@]}"
check "private key block" -E 'BEGIN [A-Z ]*PRIVATE KEY' "${files[@]}"
check "ARN" -E 'arn:aws[a-z-]*:' "${files[@]}"
check "API Gateway / Lambda URL host" -E '[a-z0-9]{10}\.execute-api\.[a-z0-9-]+\.amazonaws\.com|\.lambda-url\.[a-z0-9-]+\.on\.aws' "${files[@]}"

if ((fail)); then
  echo "SCAN FAILED: do not render or publish. Fix the plan and record again." >&2
  exit 1
fi
echo "SCAN PASSED"
