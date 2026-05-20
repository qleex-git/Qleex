#!/usr/bin/env bash
# publish-dns-cloudflare.sh — publish Postbox-related DNS records via Cloudflare API.
#
# qleex.com is delegated to Cloudflare nameservers (joan/johnathan.ns.cloudflare.com)
# rather than the Yandex Cloud DNS zone the original infra plan assumed. This
# script bridges the gap: it reads a Cloudflare API token from .secrets/prod/
# and creates/updates the email-deliverability records.
#
# Records handled (in order, each step idempotent — checks existence first):
#   1. DMARC TXT    — default `p=none` for the 14-day monitor window before tightening.
#   2. MTA-STS TXT  — RFC 8461; references the policy file at /.well-known/mta-sts.txt.
#   3. TLS-RPT TXT  — RFC 8460; failure reporting endpoint.
#   4. DKIM CNAMEs  — ONLY if .secrets/prod/postbox-identity.json is present (i.e.
#                     after `tofu apply` of the Postbox module + provision-postbox.sh).
#                     Skipped silently otherwise; safe to run before Postbox is up.
#
# All records use `proxied=false` — Cloudflare's HTTP proxy mangles non-HTTP
# record semantics (DKIM CNAMEs, SPF/DMARC/MTA-STS/TLS-RPT TXT).
#
# Usage:
#   bash deploy/scripts/publish-dns-cloudflare.sh [--dry-run]
#
# Pre-requisites:
#   - .secrets/prod/cloudflare-api.token  with permissions: Zone:DNS:Edit + Zone:Zone:Read
#                                          for zone qleex.com
#   - jq + curl on PATH
#
# Exit codes:
#   0 — all required records present (created or already existed)
#   1 — at least one create-or-update failed
#   2 — invocation error (missing token, missing tools, etc.)

set -euo pipefail

DRY_RUN=0
if [[ "${1:-}" == "--dry-run" ]]; then
    DRY_RUN=1
    shift
fi

REPO_ROOT="$(cd "$(dirname "$0")/../.." && pwd -P)"
TOKEN_FILE="${REPO_ROOT}/.secrets/prod/cloudflare-api.token"
IDENTITY_FILE="${REPO_ROOT}/.secrets/prod/postbox-identity.json"
ZONE_NAME="qleex.com"

if ! command -v jq >/dev/null 2>&1; then
    echo "ERROR: jq is required but not on PATH." >&2
    exit 2
fi

if ! command -v curl >/dev/null 2>&1; then
    echo "ERROR: curl is required but not on PATH." >&2
    exit 2
fi

if [[ ! -s "$TOKEN_FILE" ]]; then
    echo "ERROR: Cloudflare API token not found at $TOKEN_FILE" >&2
    echo "       Create one at https://dash.cloudflare.com/profile/api-tokens" >&2
    echo "       (Edit zone DNS template, scoped to qleex.com), save to that path, chmod 600." >&2
    exit 2
fi

TOKEN="$(cat "$TOKEN_FILE")"
AUTH_HEADER="Authorization: Bearer $TOKEN"
API="https://api.cloudflare.com/client/v4"

# Resolve zone ID once
ZONE_ID="$(curl -fsS -H "$AUTH_HEADER" "$API/zones?name=${ZONE_NAME}" | jq -r '.result[0].id // empty')"
if [[ -z "$ZONE_ID" ]]; then
    echo "ERROR: zone $ZONE_NAME not found by this token's scope." >&2
    exit 1
fi
echo "Zone $ZONE_NAME → $ZONE_ID"

# upsert_record TYPE NAME CONTENT — looks up existing record, creates if absent,
# updates if value drifted. Always proxied=false (TXT/CNAME shouldn't go through CF proxy).
upsert_record() {
    local type="$1" name="$2" content="$3"

    # Cloudflare API takes the full DNS name (e.g. _dmarc.qleex.com), not relative.
    local fqdn="$name"
    if [[ "$name" != *.* ]] || [[ "$name" != *.${ZONE_NAME} ]]; then
        # If caller passed "selector1._domainkey" without .qleex.com, append it.
        if [[ "$name" != "@" && "$name" != *".${ZONE_NAME}" ]]; then
            fqdn="${name}.${ZONE_NAME}"
        fi
    fi
    [[ "$name" == "@" ]] && fqdn="$ZONE_NAME"

    local existing
    existing="$(curl -fsS -H "$AUTH_HEADER" \
        "$API/zones/$ZONE_ID/dns_records?type=$type&name=$fqdn" \
        | jq -r '.result[0] // empty')"

    if [[ -n "$existing" ]]; then
        local existing_content existing_id
        existing_content="$(echo "$existing" | jq -r '.content')"
        existing_id="$(echo "$existing" | jq -r '.id')"
        if [[ "$existing_content" == "$content" ]]; then
            echo "  ✓ $type $fqdn already at desired value (id=$existing_id)"
            return 0
        fi
        echo "  ↻ $type $fqdn drifted → updating (id=$existing_id)"
        if [[ "$DRY_RUN" == "1" ]]; then
            echo "    [dry-run] would PUT $existing_content → $content"
            return 0
        fi
        curl -fsS -X PUT -H "$AUTH_HEADER" -H "Content-Type: application/json" \
            -d "$(jq -nc --arg t "$type" --arg n "$fqdn" --arg c "$content" \
                '{type:$t, name:$n, content:$c, ttl:600, proxied:false}')" \
            "$API/zones/$ZONE_ID/dns_records/$existing_id" >/dev/null
        echo "    updated."
        return 0
    fi

    echo "  + $type $fqdn → $content"
    if [[ "$DRY_RUN" == "1" ]]; then
        echo "    [dry-run] would POST create"
        return 0
    fi
    curl -fsS -X POST -H "$AUTH_HEADER" -H "Content-Type: application/json" \
        -d "$(jq -nc --arg t "$type" --arg n "$fqdn" --arg c "$content" \
            '{type:$t, name:$n, content:$c, ttl:600, proxied:false}')" \
        "$API/zones/$ZONE_ID/dns_records" >/dev/null
    echo "    created."
}

echo
echo "── DMARC ──────────────────────────────────────────"
# Stage 1 of staged DMARC rollout: p=none (monitor 14 days). Tighten to
# p=quarantine pct=25→100 then p=reject after dmarc-reports@ inbox is clean.
upsert_record TXT "_dmarc" "v=DMARC1; p=none; rua=mailto:dmarc-reports@qleex.com; ruf=mailto:dmarc-failures@qleex.com; fo=1; aspf=r; adkim=r; pct=100"

echo
echo "── MTA-STS ────────────────────────────────────────"
# id MUST change every time the policy file at https://mta-sts.qleex.com/.well-known/mta-sts.txt
# is updated. YYYYMMDDHHMM is the conventional format.
upsert_record TXT "_mta-sts" "v=STSv1; id=$(date -u +%Y%m%d%H%M)"

echo
echo "── TLS-RPT ────────────────────────────────────────"
upsert_record TXT "_smtp._tls" "v=TLSRPTv1; rua=mailto:tls-rpt@qleex.com"

echo
echo "── DKIM CNAMEs (Postbox Easy DKIM) ────────────────"
if [[ -s "$IDENTITY_FILE" ]]; then
    # The identity JSON has 3 tokens (selectors are issued by Postbox).
    # provision-postbox.sh wrote them per the SES v2 GetEmailIdentity contract:
    #   .DkimAttributes.Tokens — string array of 3 selector targets
    #     (each looks like `XYZ123ABC.dkim.amazonses.com` from Postbox's POV;
    #      the public name on our side is selector{1,2,3}._domainkey).
    mapfile -t TOKENS < <(jq -r '.DkimAttributes.Tokens[]' "$IDENTITY_FILE")
    if [[ "${#TOKENS[@]}" -ne 3 ]]; then
        echo "  WARN: expected 3 DKIM tokens in $IDENTITY_FILE, got ${#TOKENS[@]}; skipping DKIM publish." >&2
    else
        for i in 0 1 2; do
            sel="selector$((i+1))"
            upsert_record CNAME "${sel}._domainkey" "${TOKENS[$i]}.dkim.amazonses.com"
        done
    fi
else
    echo "  - Postbox identity file not found at $IDENTITY_FILE — DKIM step skipped."
    echo "    Run after \`tofu apply\` of the Postbox module + provision-postbox.sh prod qleex.com."
fi

echo
echo "✓ DNS publication complete. Verify with:"
echo "    bash deploy/scripts/check-email-dns.sh ${ZONE_NAME}"
echo
echo "Note: Cloudflare propagation is near-instant inside their network, but"
echo "external resolvers may still cache the NXDOMAIN response for the TXT/CNAME"
echo "until their TTL expires (typically 1-5 minutes for fresh records)."
