#!/usr/bin/env bash
#
# Post-deploy smoke test for the production stack.
#
# Hits every "if this is broken, the launch is broken" surface and
# fails fast on the first issue. Designed to run from any host with
# internet access (CI, dev laptop, prod VM itself), not just the
# prod VM.
#
# Default mode targets prod (https://qleex.com); override with
# --base-url for staging or local. Critical-path checks return
# non-zero on failure; advisory checks (security headers, CSP) emit
# warnings but don't fail the run by default.
#
# Usage:
#   bash deploy/scripts/smoke-test.sh
#   bash deploy/scripts/smoke-test.sh --base-url https://staging.qleex.com
#   bash deploy/scripts/smoke-test.sh --strict   # advisory checks fail too
#   bash deploy/scripts/smoke-test.sh --json     # JSON summary on stdout
#
# Exit codes:
#   0  — all critical checks passed
#   1  — at least one critical check failed
#   2  — usage error / unreachable target
#
# References:
#   docs/runbooks/deploy-rollback.md — when to run + how to interpret
#   docs/runbooks/disaster-recovery.md — final-phase verification step

set -euo pipefail

BASE="https://qleex.com"
API="https://api.qleex.com"
STRICT=false
JSON_OUT=false

while [ $# -gt 0 ]; do
  case "$1" in
    --base-url)  BASE="$2"; shift 2 ;;
    --api-url)   API="$2"; shift 2 ;;
    --strict)    STRICT=true; shift ;;
    --json)      JSON_OUT=true; shift ;;
    --help|-h)   grep '^#' "$0" | sed 's/^# \?//'; exit 0 ;;
    *) echo "Unknown arg: $1" >&2; exit 2 ;;
  esac
done

if ! command -v curl >/dev/null 2>&1; then
  echo "ERROR: curl required" >&2; exit 2
fi

PASS=0; FAIL=0; WARN=0
declare -a RESULTS=()

# ── Helpers ────────────────────────────────────────────────────────
record() {
  local kind="$1" name="$2" detail="$3"
  RESULTS+=("$(printf '%s\t%s\t%s' "$kind" "$name" "$detail")")
  case "$kind" in
    PASS) PASS=$((PASS + 1)) ;;
    FAIL) FAIL=$((FAIL + 1)) ;;
    WARN) WARN=$((WARN + 1)) ;;
  esac
  if ! $JSON_OUT; then
    case "$kind" in
      PASS) printf '\033[32m✓\033[0m  %s — %s\n' "$name" "$detail" ;;
      WARN) printf '\033[33m⚠\033[0m  %s — %s\n' "$name" "$detail" ;;
      FAIL) printf '\033[31m✗\033[0m  %s — %s\n' "$name" "$detail" ;;
    esac
  fi
}

check_status() {
  local name="$1" url="$2" expected="$3" critical="${4:-true}"
  local actual
  actual=$(curl -ksS -o /dev/null -w '%{http_code}' -m 10 "$url" 2>/dev/null || echo "000")
  if [ "$actual" = "$expected" ]; then
    record PASS "$name" "$actual"
  elif [ "$critical" = "true" ]; then
    record FAIL "$name" "expected $expected got $actual ($url)"
  else
    record WARN "$name" "expected $expected got $actual ($url)"
  fi
}

check_header() {
  local name="$1" url="$2" header="$3" pattern="$4"
  local value
  value=$(curl -ksSI -m 10 "$url" 2>/dev/null | grep -i "^${header}:" | head -1 | tr -d '\r' || true)
  if [ -z "$value" ]; then
    if $STRICT; then
      record FAIL "$name" "missing header $header"
    else
      record WARN "$name" "missing header $header"
    fi
    return
  fi
  if echo "$value" | grep -qE "$pattern"; then
    record PASS "$name" "$value"
  else
    if $STRICT; then
      record FAIL "$name" "$value (no match for /$pattern/)"
    else
      record WARN "$name" "$value (no match for /$pattern/)"
    fi
  fi
}

check_json_field() {
  local name="$1" url="$2" jq_filter="$3" expected_pattern="$4"
  local body
  body=$(curl -ksS -m 10 "$url" 2>/dev/null || echo "{}")
  if ! command -v jq >/dev/null 2>&1; then
    # jq missing — fall back to grep
    if echo "$body" | grep -qE "$expected_pattern"; then
      record PASS "$name" "matched (no jq, used grep)"
    else
      record FAIL "$name" "no match in body (no jq)"
    fi
    return
  fi
  local actual
  actual=$(echo "$body" | jq -r "$jq_filter" 2>/dev/null || echo "")
  if echo "$actual" | grep -qE "$expected_pattern"; then
    record PASS "$name" "$actual"
  else
    record FAIL "$name" "got '$actual', expected /$expected_pattern/"
  fi
}

check_tls_expiry() {
  local name="$1" host="$2"
  if ! command -v openssl >/dev/null 2>&1; then
    record WARN "$name" "openssl missing — skipped"
    return
  fi
  # Fetch the leaf cert once. Wrap s_client with `timeout` if available —
  # s_client has no portable connect-timeout flag across versions.
  local pem fetch_cmd="echo | openssl s_client -servername '$host' -connect '$host':443 2>/dev/null"
  if command -v timeout >/dev/null 2>&1; then
    pem=$(timeout 10 bash -c "$fetch_cmd" || true)
  else
    pem=$(eval "$fetch_cmd" || true)
  fi
  if [ -z "$pem" ]; then
    record FAIL "$name" "could not read cert"
    return
  fi
  # `openssl x509 -checkend N` is fully portable (no date-string parsing, which
  # GNU `date -d` and BSD `date -j -f` disagree on): exit 0 ⇒ cert valid for at
  # least N more seconds. Avoids the macOS/Linux date-format incompatibility.
  local enddate
  enddate=$(printf '%s' "$pem" | openssl x509 -noout -enddate 2>/dev/null | cut -d= -f2)
  if ! printf '%s' "$pem" | openssl x509 -noout -checkend $((7 * 86400)) >/dev/null 2>&1; then
    record FAIL "$name" "expires within 7d ($enddate) — Let's Encrypt auto-renew might be broken"
  elif ! printf '%s' "$pem" | openssl x509 -noout -checkend $((21 * 86400)) >/dev/null 2>&1; then
    record WARN "$name" "expires within 21d ($enddate)"
  else
    record PASS "$name" "valid >21d (until $enddate)"
  fi
}

# ── Critical: services respond ─────────────────────────────────────
# Backend liveness is proven by the public masters endpoint below — /actuator
# is deliberately localhost-only in the hardened prod nginx (allow 127.0.0.1;
# deny all), so from outside we instead assert it is LOCKED DOWN (403) and the
# OpenAPI schema is HIDDEN (404). Both are prod-hardening invariants.
check_status "Backend actuator locked"  "${API}/actuator/health" "403"
check_status "OpenAPI hidden in prod"    "${API}/v3/api-docs"     "404"
check_status "Frontend root"         "${BASE}/"               "200"
check_status "Frontend healthz"      "${BASE}/healthz"        "200"
check_status "Public masters list"   "${API}/api/v1/public/masters" "200"
check_status "Robots txt apex"       "${BASE}/robots.txt"     "200"
check_status "security.txt apex"     "${BASE}/.well-known/security.txt" "200"
check_status "security.txt api"      "${API}/.well-known/security.txt" "200"

# ── Critical: TLS valid for at least 7 days ───────────────────────
HOST_BASE="${BASE#https://}"; HOST_BASE="${HOST_BASE%%/*}"
HOST_API="${API#https://}";   HOST_API="${HOST_API%%/*}"
check_tls_expiry "TLS expiry $HOST_BASE" "$HOST_BASE"
check_tls_expiry "TLS expiry $HOST_API"  "$HOST_API"

# ── Advisory (warn unless --strict): security headers ─────────────
check_header "HSTS apex"        "${BASE}/"           "Strict-Transport-Security" 'max-age=[0-9]+'
check_header "HSTS api"         "${API}/actuator/health" "Strict-Transport-Security" 'max-age=[0-9]+'
check_header "X-Frame-Options"  "${BASE}/"           "X-Frame-Options"            '(DENY|SAMEORIGIN)'
check_header "X-Content-Type"   "${BASE}/"           "X-Content-Type-Options"     'nosniff'
check_header "CSP apex"         "${BASE}/"           "Content-Security-Policy"    "default-src"
check_header "Referrer-Policy"  "${BASE}/"           "Referrer-Policy"            'strict-origin|same-origin|no-referrer'

# ── Advisory: staging hosts must NOT be indexable ─────────────────
if echo "$BASE" | grep -qE "staging\."; then
  check_header "Staging X-Robots-Tag" "${BASE}/" "X-Robots-Tag" 'noindex'
fi

# ── Advisory: prod hosts must serve mta-sts.txt for email ─────────
if [ "$BASE" = "https://qleex.com" ]; then
  check_status "MTA-STS policy" "${BASE}/.well-known/mta-sts.txt" "200" false
fi

# ── Summary ───────────────────────────────────────────────────────
if $JSON_OUT; then
  printf '{"pass":%d,"fail":%d,"warn":%d,"results":[' "$PASS" "$FAIL" "$WARN"
  first=true
  for r in "${RESULTS[@]}"; do
    IFS=$'\t' read -r kind name detail <<< "$r"
    $first || printf ','
    first=false
    printf '{"kind":"%s","name":%s,"detail":%s}' \
      "$kind" \
      "$(printf '%s' "$name" | python3 -c 'import sys,json; print(json.dumps(sys.stdin.read()))' 2>/dev/null || echo "\"$name\"")" \
      "$(printf '%s' "$detail" | python3 -c 'import sys,json; print(json.dumps(sys.stdin.read()))' 2>/dev/null || echo "\"$detail\"")"
  done
  printf ']}\n'
else
  echo ""
  echo "─────────────────────────────────────────"
  printf 'Results: \033[32m%d passed\033[0m, \033[33m%d warned\033[0m, \033[31m%d failed\033[0m\n' "$PASS" "$WARN" "$FAIL"
fi

if [ "$FAIL" -gt 0 ]; then
  exit 1
fi
exit 0
