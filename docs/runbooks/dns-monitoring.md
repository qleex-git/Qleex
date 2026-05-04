# DNS Monitoring Runbook (W12.D #12)

**Status**: ops setup checklist. Activate alongside I36 status page
setup once UptimeRobot account exists.

## Why

Yandex Cloud DNS does not support DNSSEC at this time (see
`infra/terraform/modules/dns/README.md`). Without DNSSEC, the residual
risk is DNS hijack / cache poisoning at recursive resolvers; we
compensate with **active monitoring** so an unauthorized record change
or an unexpected NS rotation pages on-call within minutes.

## What to monitor

| Check | Frequency | Alert threshold |
|-------|-----------|-----------------|
| `qleex.com` A record matches expected VM IP | 5 min | 2 consecutive failures → page |
| `api.qleex.com`, `master.qleex.com`, `admin.qleex.com` A records match VM IP | 5 min | 2 consecutive failures → page |
| `qleex.com` NS records list = Yandex name servers | 15 min | 1 mismatch → warning |
| `qleex.com` SPF/DMARC/DKIM TXT records present and unchanged | 1 hour | 1 mismatch → warning |
| Authoritative DNS lookup latency from 3 vantage points (RU/EU/US) | 5 min | p95 > 500 ms → warning |

## Setup — UptimeRobot

UptimeRobot Pro ($10/mo) supports DNS monitor type with custom record
checks. Free tier offers HTTP only; for DNS monitoring you need Pro.

1. **Create monitors** (Settings → Monitors → New):
   - Type: `DNS`
   - Hostname: `qleex.com`
   - Record type: `A`
   - Expected value: `<vm-public-ip>`
   - Interval: 5 minutes
   - Repeat for `api`, `master`, `admin` subdomains.
2. **Add NS check**:
   - Type: `DNS`, record `NS`
   - Expected: `ns1.yandexcloud.net,ns2.yandexcloud.net` (sorted alpha)
   - Interval: 15 minutes
3. **Add TXT checks** for SPF / DMARC / DKIM (one monitor each).
4. **Notification routing**:
   - Critical (A-record mismatch): same channel as Alertmanager
     `#ops-critical` Telegram chat (separate bot from QleexBot —
     `TG_SYNTHETIC_BOT_TOKEN`).
   - Warning (NS / TXT drift): `#ops-warnings`.

## Setup — alternative: GitHub Actions cron

If UptimeRobot is not approved, replicate cheaply via Upptime
companion repo (`qleex-status` — see `docs/status-page.md`):

```yaml
# .github/workflows/dns-watch.yml
on:
  schedule: [{ cron: "*/5 * * * *" }]
jobs:
  dns-watch:
    runs-on: ubuntu-latest
    steps:
      - run: |
          set -e
          ACTUAL=$(dig +short qleex.com A | sort -u | head -1)
          EXPECTED="${{ secrets.PROD_VM_IP }}"
          if [ "$ACTUAL" != "$EXPECTED" ]; then
            echo "DNS mismatch: got $ACTUAL, expected $EXPECTED" >&2
            curl -fsS -X POST \
              "https://api.telegram.org/bot${{ secrets.TG_SYNTHETIC_BOT_TOKEN }}/sendMessage" \
              -d chat_id="${{ secrets.TG_CRITICAL_CHAT_ID }}" \
              -d text="DNS hijack suspected: qleex.com A=$ACTUAL (expected $EXPECTED)"
            exit 1
          fi
```

GitHub Actions cron has ±15 min jitter under load; UptimeRobot is more
deterministic. Use GHA only as a fallback or for non-critical zones.

## Response

If a DNS A-record alert fires:

1. **Confirm from another vantage**:
   ```sh
   dig +short qleex.com @8.8.8.8
   dig +short qleex.com @1.1.1.1
   dig +short qleex.com @ns1.yandexcloud.net
   ```
2. **Check the registrar dashboard** — has someone changed delegation?
   - reg.ru / RU-CENTER login → domain → NS list. Should be Yandex
     name servers.
3. **Check Yandex Cloud DNS console** — is the zone still present? Has
   anyone rotated records?
   - Audit Trail in Yandex console shows last 90 days of zone edits.
4. **If hijack confirmed**:
   - Restore correct A-records via `tofu apply` from clean state.
   - Lock the registrar account (2FA + transfer-lock).
   - Rotate any credentials that may have been exfiltrated via fake
     login pages served from the hijacked IP.
   - File incident postmortem (`docs/postmortems/`).

## DNSSEC — when Yandex ships it

Track via Yandex Cloud changelog. When DNSSEC lands:

1. Enable on the zone (likely a `dnssec = true` flag in
   `yandex_dns_zone`).
2. Copy DS records from Yandex console to the registrar.
3. Wait for the chain-of-trust to validate (`dig +dnssec qleex.com`
   returns `ad` flag).
4. Update this runbook to mark monitoring as "DNSSEC-backed".
