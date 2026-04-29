# Status Page (Upptime + UptimeRobot)

> Status: docs/setup-checklist (2026-04-30, W9.6). Operational
> activation requires creating a separate GitHub repo
> (`qleex-status`) and a UptimeRobot account — both are ops-only,
> no code changes in this repo.

## What it provides

A public `https://status.qleex.com` page that shows:
- Per-service up/down indicator (qleex.com, master.qleex.com,
  api.qleex.com, admin.qleex.com).
- 90-day historical uptime per service.
- A timeline of incidents with operator-written postmortems.

External-only — no dependency on our prod infra. When prod is on
fire, the status page must still answer; that's the whole point.

## Why two tools

**Upptime** (https://upptime.js.org/) is a GitHub Actions–driven
uptime monitor. The repo IS the database: every check writes to
`history/<service>.yml`, every incident becomes an Issue.
- Pros: free, GitHub-native (PRs for postmortems), no separate
  account, hosts the page on GitHub Pages.
- Cons: 5-minute resolution (GHA cron min), no SMS alerts.

**UptimeRobot** (https://uptimerobot.com/) is a paid SaaS uptime
monitor.
- Pros: 1-minute resolution, SMS + Telegram alerts, SSL-expiry
  monitoring, multi-region probes.
- Cons: $10/mo per 50 monitors, separate account/billing.

Use both: Upptime for the public page (free, transparent), UptimeRobot
for paging (1-min resolution, multi-region).

## Setup checklist (one-time)

### 1. Upptime repository

```bash
# Create the public companion repo.
gh repo create qleex-git/qleex-status --public \
  --description "Qleex status page — Upptime"

# Bootstrap from upstream template.
git clone https://github.com/upptime/upptime.git qleex-status
cd qleex-status
rm -rf .git && git init
gh repo set-default qleex-git/qleex-status
```

### 2. `.upptimerc.yml`

```yaml
owner: qleex-git
repo: qleex-status

sites:
  - name: Public website
    url: https://qleex.com
    expectedStatusCodes: [200]
  - name: Master cabinet
    url: https://master.qleex.com
    expectedStatusCodes: [200]
  - name: Admin cabinet
    url: https://admin.qleex.com
    expectedStatusCodes: [200]
  - name: Backend API
    url: https://api.qleex.com/actuator/health
    expectedStatusCodes: [200]
    headers:
      - "User-Agent: Upptime"
  - name: Telegram client bot
    url: https://api.telegram.org/bot$TELEGRAM_CLIENT_BOT_TOKEN/getMe
    method: GET
    expectedStatusCodes: [200]

status-website:
  cname: status.qleex.com
  logoUrl: https://qleex.com/qleex-logo.svg
  name: Qleex Status
  introTitle: Qleex platform health
  introMessage: |
    Live status of qleex.com, master/admin cabinets, the backend API,
    and the Telegram bots. Incidents are posted as GitHub issues —
    subscribe by watching the `qleex-status` repo for ops-only
    notifications.
  navbar:
    - title: Status
      href: /
    - title: GitHub
      href: https://github.com/qleex-git/qleex-status

# Slack/Telegram notifications: configured via repo secrets, not here.
notifications:
  - type: telegram
    chatId: "$TELEGRAM_STATUS_CHAT_ID"
    botToken: "$TELEGRAM_STATUS_BOT_TOKEN"
```

Required GitHub secrets in `qleex-status`:
- `GH_PAT` — fine-grained token with `Contents: write`, `Issues: write`,
  `Pages: write` on this repo only.
- `TELEGRAM_STATUS_BOT_TOKEN`, `TELEGRAM_STATUS_CHAT_ID` — for ops
  notifications.

### 3. DNS for `status.qleex.com`

CNAME → `qleex-git.github.io` (GitHub Pages). Yandex DNS, TTL 300.

### 4. UptimeRobot

1. Create account, paid plan.
2. Add 5 monitors mirroring Upptime's:
   - qleex.com (1-min, HTTP)
   - master.qleex.com (1-min, HTTP)
   - admin.qleex.com (1-min, HTTP)
   - api.qleex.com/actuator/health (1-min, keyword="UP")
   - Telegram bot (5-min, getMe)
3. Configure alert contacts: `oncall@qleex.com` mailing list +
   Telegram `@qleex-ops-pager` channel + SMS to oncall rotation.
4. Multi-region probing: enable EU + Asia (RU users hit Asia routing).

## Incident posting

Use `incident-post.sh` (in `deploy/scripts/`) to file a status-page
incident from the command line:

```bash
deploy/scripts/incident-post.sh \
  --severity major \
  --title "Database failover in progress" \
  --services "Backend API,Master cabinet" \
  --message "PG primary failed at 14:32 UTC; promoting replica. ETA 15min."
```

The script is a thin wrapper over `gh issue create` against
`qleex-git/qleex-status` with the right labels — Upptime renders
issues with `incident` label as bullets on the public page.

(`incident-post.sh` is a follow-up — pending creation of the
`qleex-status` repo. The shell skeleton lives in `deploy/scripts/`
once activated.)

## Operations

- **Subscribing**: ops staff watch `qleex-status` repo. Status page
  is read-only public.
- **False positives**: Upptime occasionally flags 5-second blips. If
  the same site flaps >3 times/day, raise the timeout (default 10s).
- **Pages domain TLS**: GitHub auto-renews via Let's Encrypt. Watch
  `cname-changed` workflow runs in `qleex-status`.
- **Postmortem flow**: file an issue → use `incident.md` template
  (Upptime ships one) → close with resolution comment → Upptime
  renders the timeline automatically.

## Cost

| | One-off | Monthly |
|--|--|--|
| Upptime + GitHub Pages | 0 | 0 |
| UptimeRobot Pro (50 monitors) | 0 | $10 |
| status.qleex.com DNS (Yandex) | 0 | 0 (already have zone) |
| Total | 0 | $10 |

## Why not StatusPage.io / Better Stack

We could; they're polished. $30-100/mo per service. For a pre-launch
project with 5 monitors, Upptime + UptimeRobot covers everything we
need at $10/mo. Revisit when we have ≥10 services or need on-call
rotation management built into the tool.
