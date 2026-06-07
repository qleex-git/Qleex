#!/usr/bin/env bash
# check-email-dns.sh — DNS pre-flight before `tofu apply` in a Postbox-using
# environment, and gate before flipping app.email.feature.enabled-categories=ALL.
#
# Verifies, against the public DNS resolver:
#   1. Postbox BYODKIM TXT record (<selector>._domainkey, default pb2) resolves.
#   2. SPF TXT record includes Postbox's send infrastructure.
#   3. DMARC TXT record exists with `p=quarantine` or `p=reject` (cutover stage).
#   4. MTA-STS policy + TLS-RPT record exist.
#   5. BIMI selector (`default._bimi`) optional but warned-if-missing.
#
# Exit codes:
#   0 — every required record present + plausibly correct.
#   1 — one or more required records missing or malformed.
#   2 — script invocation error.
#
# Usage: ./check-email-dns.sh <domain>
#        ./check-email-dns.sh qleex.com
#        ./check-email-dns.sh sandbox.qleex.com

set -euo pipefail

DOMAIN="${1:-}"
if [[ -z "$DOMAIN" ]]; then
    echo "Usage: $0 <domain>" >&2
    exit 2
fi

# `dig` is not bundled with Windows Git Bash; without this check the script
# silently mis-reports every required record as missing (the `value=$(dig …)`
# substitution returns empty when dig is absent, falling into the "no record"
# branch). Fail loudly so the operator can't take the false-negative as gospel.
# Linux/Mac CI shells have dig via dnsutils / bind9-host packages.
if ! command -v dig >/dev/null 2>&1; then
    echo "ERROR: \`dig\` is required but not on PATH." >&2
    echo "  - Windows Git Bash: run via WSL (\`wsl bash deploy/scripts/check-email-dns.sh $DOMAIN\`)" >&2
    echo "                       OR use PowerShell \`Resolve-DnsName -Server 1.1.1.1\` manually." >&2
    echo "  - Linux:  apt-get install dnsutils  /  dnf install bind-utils" >&2
    echo "  - macOS:  dig ships with the system; verify PATH." >&2
    exit 2
fi

# `dig +short` keeps stdout to value-only; we route stderr to /dev/null so the
# script output stays focused. Use 1.1.1.1 as resolver — it's an authoritative
# public resolver, no enterprise DNS rewrite to mask what an external recipient
# (Gmail, Yandex Mail) would see.
DIG_OPTS="+short @1.1.1.1"

errors=0
warnings=0

ok()    { printf '  \033[32m✓\033[0m %s\n' "$1"; }
fail()  { printf '  \033[31m✗\033[0m %s\n' "$1"; errors=$((errors + 1)); }
warn()  { printf '  \033[33m!\033[0m %s\n' "$1"; warnings=$((warnings + 1)); }
check_record() {
    local label="$1"; local name="$2"; local rrtype="$3"; local pattern="$4"
    local value
    value=$(dig $DIG_OPTS "$name" "$rrtype" 2>/dev/null | head -1 || true)
    if [[ -z "$value" ]]; then
        fail "$label: $name $rrtype — no record"
        return
    fi
    if [[ -n "$pattern" && ! "$value" =~ $pattern ]]; then
        fail "$label: $name $rrtype — value '$value' does not match expected pattern /$pattern/"
        return
    fi
    ok "$label: $value"
}

echo "Postbox DNS pre-flight for $DOMAIN"
echo

# Yandex Cloud Postbox uses BYODKIM (Bring Your Own DKIM), NOT AWS-style Easy
# DKIM. There is ONE TXT record at `<selector>._domainkey.<domain>` holding the
# public key (`v=DKIM1;...;p=<base64>`), not three CNAMEs. The selector is chosen
# at provision time (default `pb2`); override with DKIM_SELECTOR=... if you rotated.
DKIM_SELECTOR="${DKIM_SELECTOR:-pb2}"
echo "DKIM (Postbox BYODKIM — TXT at ${DKIM_SELECTOR}._domainkey):"
check_record \
    "${DKIM_SELECTOR}._domainkey" \
    "${DKIM_SELECTOR}._domainkey.${DOMAIN}" \
    TXT \
    'v=DKIM1'

echo
echo "SPF (sender policy framework):"
spf=$(dig $DIG_OPTS "$DOMAIN" TXT 2>/dev/null | tr -d '"' | grep -E '^v=spf1 ' || true)
if [[ -z "$spf" ]]; then
    fail "@ TXT — no v=spf1 record"
elif [[ "$spf" == *"include:postbox.cloud.yandex.net"* || "$spf" == *"include:_spf.yandex.net"* ]]; then
    ok "$spf"
elif [[ "$spf" == *"redirect=_spf.yandex.net"* || "$spf" == *"redirect=postbox.cloud.yandex.net"* ]]; then
    # RFC 7208 §6.1 — `redirect=domain` IS a valid SPF mechanism, equivalent
    # to `include=domain` for the chained evaluation (the redirect target's
    # SPF replaces the current record's evaluation). Yandex 360 / Yandex Mail
    # for Domains publishes `v=spf1 redirect=_spf.yandex.net` as the canonical
    # form for domain owners hosting both mailboxes + Postbox sends through
    # the same Yandex infra. The Postbox-include path is also valid; both
    # mechanisms route mail through Yandex's authorized sender list.
    ok "$spf (redirect= form — RFC 7208 §6.1 equivalent to include=)"
else
    fail "v=spf1 record present but missing Postbox include: or redirect=: $spf"
fi

echo
echo "DMARC:"
dmarc=$(dig $DIG_OPTS "_dmarc.${DOMAIN}" TXT 2>/dev/null | tr -d '"' | grep -E '^v=DMARC1' || true)
if [[ -z "$dmarc" ]]; then
    fail "_dmarc.$DOMAIN TXT — no record"
else
    if [[ "$dmarc" == *"p=reject"* ]]; then
        ok "DMARC at p=reject — full enforcement: $dmarc"
    elif [[ "$dmarc" == *"p=quarantine"* ]]; then
        ok "DMARC at p=quarantine — staged rollout: $dmarc"
    elif [[ "$dmarc" == *"p=none"* ]]; then
        warn "DMARC at p=none — monitoring only, NOT enforcement: $dmarc"
    else
        fail "DMARC missing p= directive: $dmarc"
    fi
    [[ "$dmarc" != *"rua="* ]] && warn "DMARC has no rua= aggregate-report URI — auditing impossible"
fi

echo
echo "MTA-STS + TLS-RPT (RFC 8461 / 8460):"
check_record "MTA-STS TXT" "_mta-sts.${DOMAIN}" TXT 'v=STSv1'
check_record "TLS-RPT TXT" "_smtp._tls.${DOMAIN}" TXT 'v=TLSRPTv1'

echo
echo "BIMI (optional):"
bimi=$(dig $DIG_OPTS "default._bimi.${DOMAIN}" TXT 2>/dev/null | tr -d '"' | grep -E '^v=BIMI1' || true)
if [[ -z "$bimi" ]]; then
    warn "BIMI not published — Gmail / Yahoo will not show the brand logo. Acceptable in early rollout."
else
    ok "$bimi"
    [[ "$bimi" != *"a="* ]] && warn "BIMI has no a= VMC URL — Apple Mail + most Gmail tiers will not render the logo without a verified VMC."
fi

echo
echo "──────────────────────────────────────────────────────────────────────────"
if [[ $errors -gt 0 ]]; then
    printf '\033[31m%d error(s), %d warning(s) — Postbox cutover MUST NOT proceed.\033[0m\n' "$errors" "$warnings"
    exit 1
fi
if [[ $warnings -gt 0 ]]; then
    printf '\033[33m0 errors, %d warning(s) — review before cutover.\033[0m\n' "$warnings"
    exit 0
fi
printf '\033[32mAll required records present. Postbox cutover is unblocked.\033[0m\n'
