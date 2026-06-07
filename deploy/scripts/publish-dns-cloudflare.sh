#!/usr/bin/env bash
# publish-dns-cloudflare.sh — publish Postbox-related DNS records via Cloudflare API.
#
# qleex.com is delegated to Cloudflare nameservers (joan/johnathan.ns.cloudflare.com)
# rather than the Yandex Cloud DNS zone the original infra plan assumed. This
# script bridges the gap: it reads a Cloudflare API token from .secrets/prod/
# and creates/updates the email-deliverability records.
#
# Records handled (in order, each step idempotent — checks existence first):
#   1. DMARC TXT    — `p=quarantine` (DKIM verified + SPF aligned; monitor dmarc-reports@).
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
# DMARC policy: p=quarantine (2026-06-08 decision — DKIM verified + SPF aligned,
# fresh domain with no legacy mail flow, so we skip the p=none monitor window).
# Monitor dmarc-reports@qleex.com after the first live sends; if pass-rate isn't
# ~100%, revert to p=none. Escalate to p=reject post-soak.
upsert_record TXT "_dmarc" "v=DMARC1; p=quarantine; rua=mailto:dmarc-reports@qleex.com; ruf=mailto:dmarc-failures@qleex.com; fo=1; aspf=r; adkim=r; pct=100"

echo
echo "── MTA-STS ────────────────────────────────────────"
# id MUST change every time the policy file at https://mta-sts.qleex.com/.well-known/mta-sts.txt
# is updated. YYYYMMDDHHMM is the conventional format.
upsert_record TXT "_mta-sts" "v=STSv1; id=$(date -u +%Y%m%d%H%M)"

echo
echo "── TLS-RPT ────────────────────────────────────────"
upsert_record TXT "_smtp._tls" "v=TLSRPTv1; rua=mailto:tls-rpt@qleex.com"

echo
echo "── DKIM TXT (Postbox BYODKIM) ────────────────────"
# Yandex Cloud Postbox uses BYODKIM: ONE TXT record carrying the public key, NOT
# three Easy-DKIM CNAMEs. provision-postbox.sh writes the exact record under
# `.DkimTxtRecord {name,type,value}` in $IDENTITY_FILE. The value (> 255 chars for
# a 2048-bit key) is auto-split into multiple strings by Cloudflare — fine, DKIM
# verifiers concatenate them.
if [[ -s "$IDENTITY_FILE" ]] && jq -e '.DkimTxtRecord.name' "$IDENTITY_FILE" >/dev/null 2>&1; then
    DKIM_NAME=$(jq -r '.DkimTxtRecord.name' "$IDENTITY_FILE")
    DKIM_VALUE=$(jq -r '.DkimTxtRecord.value' "$IDENTITY_FILE")
    # upsert_record appends .$ZONE_NAME if the name has no dot-suffix; pass the bare
    # `<selector>._domainkey` label to match the helper's convention.
    SHORT_NAME="${DKIM_NAME%.${ZONE_NAME}}"
    upsert_record TXT "$SHORT_NAME" "$DKIM_VALUE"
    echo "  NOTE: publish this TXT and let it propagate BEFORE Postbox verifies — it"
    echo "  caches a negative DNS result for ~30 min (SOA min-TTL). See provision-postbox.sh."
else
    echo "  - Postbox identity file (or .DkimTxtRecord) not found at $IDENTITY_FILE — DKIM step skipped."
    echo "    Run provision-postbox.sh prod qleex.com first (it writes the BYODKIM TXT record)."
fi

echo
echo "✓ DNS publication complete. Verify with:"
echo "    bash deploy/scripts/check-email-dns.sh ${ZONE_NAME}"
echo
echo "Note: Cloudflare propagation is near-instant inside their network, but"
echo "external resolvers may still cache the NXDOMAIN response for the TXT/CNAME"
echo "until their TTL expires (typically 1-5 minutes for fresh records)."
