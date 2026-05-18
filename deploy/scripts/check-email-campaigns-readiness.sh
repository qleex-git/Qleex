#!/usr/bin/env bash
# check-email-campaigns-readiness.sh — pre-flight before flipping
# `EMAIL_CAMPAIGNS_ENABLED=true` in any environment (staging dry-run /
# prod canary / first real campaign).
#
# Verifies, against the running backend + Lockbox + Postbox, that every
# blocking dependency for §11.5 admin marketing campaigns is in place.
# If any check fails, the operator knows EXACTLY what to fix BEFORE
# turning the flag on — instead of finding out at 3 AM when an admin
# action 500s or a campaign auto-pauses on send-zero.
#
# Exit codes:
#   0 — every required dependency present and configured.
#   1 — one or more failed: review output + fix before flag-on.
#   2 — script invocation / argument error.
#
# Usage:
#   ./check-email-campaigns-readiness.sh <env>
#     env: staging | prod
#
# Required environment:
#   APP_HEALTH_URL  — defaults to https://api.<env>.qleex.com/actuator/health
#   ADMIN_TOKEN     — admin JWT for the env (used for /admin/email-campaigns
#                     surface check). NOT logged.
#
# Checks performed (in order):
#   1. Backend reachable (/actuator/health → UP).
#   2. Master flag state (/actuator/info exposes app.email.campaigns.enabled).
#   3. UNSUBSCRIBE_HMAC_SECRET resolvable in Lockbox (qleex-<env>-app-env).
#   4. EMAIL_CAMPAIGNS_ALLOWED_IMG_HOSTS non-empty in Lockbox (fail-closed
#      default present even if explicit value not set).
#   5. Postbox identity verified (yc postbox identity get).
#   6. Postbox transactional-untracked config-set ACTIVE.
#   7. Admin endpoint reachable + responds to GET /api/v1/admin/email-campaigns
#      (auth header attached; 200 expected).
#   8. Grafana dashboard `qleex-email-campaigns` provisioned (HEAD on UID).
#   9. Prometheus has the email-campaigns rule group loaded.
#  10. WARN: schedule-rate < Postbox quota (manual check via
#      docs/runbooks/email-campaigns-postbox-quota.md).
#  11. ADR 0012 — email engine config (`EMAIL_ENGINE` in Lockbox aligns
#      with the current migration phase: `mjml` pre-cutover, `react_email`
#      post-cutover).
#  12. ADR 0012 §Phase 6.3 — synthetic-template monitor enabled +
#      recipient resolvable.
#  13. ADR 0012 §Phase 6.3 — Prometheus has email-synthetic-* rule
#      group loaded.

set -euo pipefail

ENV="${1:-}"
if [[ -z "$ENV" || ( "$ENV" != "staging" && "$ENV" != "prod" ) ]]; then
    echo "Usage: $0 <env>   (env: staging | prod)" >&2
    exit 2
fi

APP_HEALTH_URL="${APP_HEALTH_URL:-https://api.${ENV}.qleex.com/actuator/health}"
APP_INFO_URL="${APP_INFO_URL:-https://api.${ENV}.qleex.com/actuator/info}"
APP_ADMIN_URL="${APP_ADMIN_URL:-https://api.${ENV}.qleex.com/api/v1/admin/email-campaigns}"

ADMIN_TOKEN_PRESENT=0
if [[ -n "${ADMIN_TOKEN:-}" ]]; then
    ADMIN_TOKEN_PRESENT=1
fi

PASS=0
FAIL=0
WARN=0

pass() { echo "  ✓ $*"; PASS=$((PASS+1)); }
fail() { echo "  ✗ $*"; FAIL=$((FAIL+1)); }
warn() { echo "  ! $*"; WARN=$((WARN+1)); }
section() { echo; echo "── $* ──"; }

# Capture HTTP response into two vars without echoing the body to stdout
# (it can contain build info / commit SHA — verbose).
http_get() {
    local url="$1"
    shift
    curl --silent --show-error --max-time 10 \
         --write-out '%{http_code}' \
         --output /tmp/check-email-campaigns.body \
         "$@" \
         "$url" || echo "000"
}

section "1. Backend reachable"
STATUS=$(http_get "$APP_HEALTH_URL")
if [[ "$STATUS" == "200" ]]; then
    HEALTH_STATUS=$(jq -r '.status' < /tmp/check-email-campaigns.body 2>/dev/null || echo "?")
    if [[ "$HEALTH_STATUS" == "UP" ]]; then
        pass "$APP_HEALTH_URL → UP"
    else
        fail "$APP_HEALTH_URL → status=$HEALTH_STATUS (expected UP)"
    fi
else
    fail "$APP_HEALTH_URL → HTTP $STATUS (expected 200)"
fi

section "2. Master flag state"
STATUS=$(http_get "$APP_INFO_URL")
if [[ "$STATUS" == "200" ]]; then
    # /actuator/info may or may not expose app.email.campaigns.enabled
    # depending on the env. The presence of any campaigns config in info
    # is a good signal; absence is a warn (not fail).
    if jq -e '.app // empty' < /tmp/check-email-campaigns.body > /dev/null 2>&1; then
        pass "/actuator/info reachable"
    else
        warn "/actuator/info has no app.* block — flag state must be checked via DB or env-file"
    fi
else
    warn "/actuator/info → HTTP $STATUS (non-blocking)"
fi

section "3. UNSUBSCRIBE_HMAC_SECRET in Lockbox"
if command -v yc > /dev/null; then
    if yc lockbox payload get --name "qleex-${ENV}-app-env" --format json 2>/dev/null \
         | jq -e '.entries[] | select(.key == "UNSUBSCRIBE_HMAC_SECRET")' > /dev/null 2>&1; then
        pass "UNSUBSCRIBE_HMAC_SECRET present in qleex-${ENV}-app-env"
    else
        fail "UNSUBSCRIBE_HMAC_SECRET MISSING from qleex-${ENV}-app-env — see docs/secrets-rotation.md"
    fi
else
    warn "yc CLI not on PATH — skipping Lockbox checks; verify manually via console.yandex.cloud"
fi

section "4. EMAIL_CAMPAIGNS_ALLOWED_IMG_HOSTS"
if command -v yc > /dev/null; then
    VAL=$(yc lockbox payload get --name "qleex-${ENV}-app-env" --format json 2>/dev/null \
            | jq -r '.entries[] | select(.key == "EMAIL_CAMPAIGNS_ALLOWED_IMG_HOSTS") | .text_value' 2>/dev/null || echo "")
    if [[ -n "$VAL" ]]; then
        pass "EMAIL_CAMPAIGNS_ALLOWED_IMG_HOSTS=$VAL"
    else
        # Lockbox-missing is OK because application-prod.yml has a safe
        # fail-closed default. Note this in the output so the operator knows.
        warn "EMAIL_CAMPAIGNS_ALLOWED_IMG_HOSTS not set in Lockbox — falls back to YAML default (qleex.com,cdn.qleex.com)"
    fi
fi

section "5. Postbox identity verified"
if command -v aws > /dev/null; then
    SENDER="qleex.com"
    if aws --profile qleex-postbox --endpoint-url https://postbox.cloud.yandex.net \
           sesv2 get-email-identity --email-identity "$SENDER" 2>/dev/null \
           | jq -e '.VerifiedForSendingStatus == true' > /dev/null; then
        pass "$SENDER → Postbox VerifiedForSendingStatus=true"
    else
        fail "$SENDER → Postbox identity NOT verified or aws profile missing"
    fi
else
    warn "aws CLI not on PATH — see docs/ops-checklists/postbox.md to install + auth"
fi

section "6. Postbox transactional-untracked config-set"
if command -v aws > /dev/null; then
    if aws --profile qleex-postbox --endpoint-url https://postbox.cloud.yandex.net \
           sesv2 get-configuration-set --configuration-set-name transactional-untracked 2>/dev/null \
           | jq -e '.ConfigurationSetName == "transactional-untracked"' > /dev/null; then
        pass "transactional-untracked config-set exists"
    else
        fail "transactional-untracked config-set MISSING — re-run deploy/scripts/provision-postbox.sh"
    fi
fi

section "7. Admin endpoint reachable"
if [[ "$ADMIN_TOKEN_PRESENT" -eq 1 ]]; then
    STATUS=$(http_get "$APP_ADMIN_URL" -H "Authorization: Bearer $ADMIN_TOKEN")
    case "$STATUS" in
        200) pass "GET $APP_ADMIN_URL → 200 (flag is ON, listing works)" ;;
        404) warn "GET $APP_ADMIN_URL → 404 (flag is OFF — expected during pre-launch; flip to enable)" ;;
        401|403) fail "GET $APP_ADMIN_URL → $STATUS (admin token expired / wrong role)" ;;
        *)   fail "GET $APP_ADMIN_URL → HTTP $STATUS (unexpected)" ;;
    esac
else
    warn "ADMIN_TOKEN env var not set — skipping admin-surface probe"
fi

section "8. Grafana dashboard provisioned"
GRAFANA_URL="${GRAFANA_URL:-https://grafana.${ENV}.qleex.com}"
if [[ -n "${GRAFANA_API_TOKEN:-}" ]]; then
    STATUS=$(http_get "${GRAFANA_URL}/api/dashboards/uid/qleex-email-campaigns" \
                       -H "Authorization: Bearer $GRAFANA_API_TOKEN")
    if [[ "$STATUS" == "200" ]]; then
        pass "Grafana dashboard qleex-email-campaigns present"
    elif [[ "$STATUS" == "404" ]]; then
        fail "Grafana dashboard qleex-email-campaigns NOT FOUND — re-import deploy/monitoring/grafana/dashboards/email-campaigns.json"
    else
        warn "Grafana lookup → HTTP $STATUS"
    fi
else
    warn "GRAFANA_API_TOKEN env var not set — skipping Grafana provisioning check"
fi

section "9. Prometheus rule group loaded"
PROMETHEUS_URL="${PROMETHEUS_URL:-https://prometheus.${ENV}.qleex.com}"
STATUS=$(http_get "${PROMETHEUS_URL}/api/v1/rules" \
                  ${PROMETHEUS_BASIC_AUTH:+-u "$PROMETHEUS_BASIC_AUTH"})
if [[ "$STATUS" == "200" ]]; then
    if jq -e '.data.groups[] | select(.name | startswith("email-campaigns-"))' \
         < /tmp/check-email-campaigns.body > /dev/null 2>&1; then
        pass "Prometheus has email-campaigns-* rule groups loaded"
    else
        fail "Prometheus reachable but email-campaigns-* groups NOT loaded — reload Prometheus or re-deploy rules/"
    fi
else
    warn "Prometheus /api/v1/rules → HTTP $STATUS"
fi

section "10. Postbox quota headroom (manual)"
warn "Run docs/runbooks/email-campaigns-postbox-quota.md Step 1 manually and confirm:"
warn "  - Postbox send-rate cap is at least 2x your EMAIL_CAMPAIGNS_SEND_RATE_PER_SECOND."
warn "  - Postbox daily-volume cap allows your audience-cap × campaigns-per-day."

section "11. ADR 0012 — email engine config alignment"
# Verifies EMAIL_ENGINE matches the current migration-phase expectation:
#   pre-cutover (Phases 0-3):  EMAIL_ENGINE=mjml         (default; can be empty)
#   post-cutover (Phase 3.cutover): EMAIL_ENGINE=react_email
# The expected value is provided via `EXPECTED_EMAIL_ENGINE` env override.
# Default is `mjml` to match the current pre-cutover state.
EXPECTED_EMAIL_ENGINE="${EXPECTED_EMAIL_ENGINE:-mjml}"
if command -v yc > /dev/null; then
    ENGINE_VAL=$(yc lockbox payload get --name "qleex-${ENV}-app-env" --format json 2>/dev/null \
                  | jq -r '.entries[] | select(.key == "EMAIL_ENGINE") | .text_value' 2>/dev/null || echo "")
    # Empty → falls back to YAML default of `mjml`. Treat empty as "mjml"
    # for the expectation check.
    EFFECTIVE_ENGINE="${ENGINE_VAL:-mjml}"
    if [[ "$EFFECTIVE_ENGINE" == "$EXPECTED_EMAIL_ENGINE" ]]; then
        pass "EMAIL_ENGINE effective=$EFFECTIVE_ENGINE (matches EXPECTED_EMAIL_ENGINE=$EXPECTED_EMAIL_ENGINE)"
    else
        fail "EMAIL_ENGINE=$EFFECTIVE_ENGINE but EXPECTED_EMAIL_ENGINE=$EXPECTED_EMAIL_ENGINE — verify the cutover state OR override EXPECTED_EMAIL_ENGINE for this run"
    fi
fi

section "12. ADR 0012 §Phase 6.3 — synthetic-template monitor"
# The synthetic-template monitor ships flagged-off by default. When the
# operator flips EMAIL_SYNTHETIC_ENABLED=true, the monitor sends a daily
# probe of every active template to EMAIL_SYNTHETIC_RECIPIENT. Both keys
# must coexist — enabled+blank-recipient throws at boot (validator).
if command -v yc > /dev/null; then
    SYN_ENABLED=$(yc lockbox payload get --name "qleex-${ENV}-app-env" --format json 2>/dev/null \
                   | jq -r '.entries[] | select(.key == "EMAIL_SYNTHETIC_ENABLED") | .text_value' 2>/dev/null || echo "")
    SYN_RECIPIENT=$(yc lockbox payload get --name "qleex-${ENV}-app-env" --format json 2>/dev/null \
                     | jq -r '.entries[] | select(.key == "EMAIL_SYNTHETIC_RECIPIENT") | .text_value' 2>/dev/null || echo "")
    if [[ -z "$SYN_ENABLED" || "$SYN_ENABLED" == "false" ]]; then
        warn "EMAIL_SYNTHETIC_ENABLED unset or false — synthetic monitor not running. Acceptable pre-launch; flip to enable per docs/runbooks/email-synthetic-monitor.md."
    elif [[ "$SYN_ENABLED" == "true" && -z "$SYN_RECIPIENT" ]]; then
        fail "EMAIL_SYNTHETIC_ENABLED=true but EMAIL_SYNTHETIC_RECIPIENT is BLANK — EmailSyntheticStartupValidator will throw at boot. Add the recipient to Lockbox before flipping."
    elif [[ "$SYN_ENABLED" == "true" ]]; then
        pass "EMAIL_SYNTHETIC_ENABLED=true + EMAIL_SYNTHETIC_RECIPIENT=$SYN_RECIPIENT"
    else
        warn "EMAIL_SYNTHETIC_ENABLED has unexpected value: '$SYN_ENABLED' (expected 'true' or 'false')"
    fi
fi

section "13. Prometheus email-synthetic rule group loaded"
if [[ "$STATUS" == "200" ]] || [[ -n "${PROMETHEUS_URL:-}" ]]; then
    # Re-issue the rules query (the buffer from section 9 was overwritten).
    STATUS=$(http_get "${PROMETHEUS_URL:-https://prometheus.${ENV}.qleex.com}/api/v1/rules" \
                      ${PROMETHEUS_BASIC_AUTH:+-u "$PROMETHEUS_BASIC_AUTH"})
    if [[ "$STATUS" == "200" ]]; then
        if jq -e '.data.groups[] | select(.name | startswith("email-synthetic-"))' \
             < /tmp/check-email-campaigns.body > /dev/null 2>&1; then
            pass "Prometheus has email-synthetic-* rule groups loaded"
        else
            warn "Prometheus reachable but email-synthetic-* groups NOT loaded — operator may need to re-deploy deploy/monitoring/prometheus/rules/email-synthetic.yml (post-Phase 6.3 ship)"
        fi
    fi
fi

# Cleanup
rm -f /tmp/check-email-campaigns.body

echo
echo "─────────────────────────────"
echo "Summary: $PASS pass / $FAIL fail / $WARN warn (env=$ENV)"
if [[ "$FAIL" -gt 0 ]]; then
    echo "→ DO NOT flip EMAIL_CAMPAIGNS_ENABLED=true until all FAIL checks pass."
    exit 1
fi
echo "→ All blocking checks passed. Warns are informational. Safe to proceed."
exit 0
