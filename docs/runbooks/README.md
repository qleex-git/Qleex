# Qleex Runbooks

Operator-facing playbooks for production incidents and routine ops.

## Index

### Incident response

| Runbook | When to use |
|---|---|
| [payments-failing.md](payments-failing.md) | Payment success rate dropped, T-Bank webhook failures, refund stuck |
| [database-down.md](database-down.md) | Backend can't reach Postgres, connection pool exhausted, replica lag |
| [redis-down.md](redis-down.md) | Cache unavailable, scheduler lock not held, rate-limit bypass |
| [high-latency.md](high-latency.md) | p95 > 500ms alert, slow endpoints, thread/heap exhaustion |
| [telegram-bot-down.md](telegram-bot-down.md) | Bot polling stalled, notifications not delivered, leader election flap |
| [deploy-rollback.md](deploy-rollback.md) | Bad release in production, need to revert image + DB migration |
| [disaster-recovery.md](disaster-recovery.md) | Full prod loss, restore from cold backup, rebuild infrastructure |
| [data-breach.md](data-breach.md) | PII / payment data exposure, Роскомнадзор / users notification |
| [audit-chain-failover.md](audit-chain-failover.md) | V25 audit hash chain divergence, PITR detection (existing) |
| [v25-rollback.md](v25-rollback.md) | Roll back V25 hash-chain migration (existing) |
| [dns-monitoring.md](dns-monitoring.md) | DNS hijack alert, A/NS/TXT record drift (existing) |

### Routine ops

| Runbook | Cadence |
|---|---|
| [on-call.md](on-call.md) | Weekly rotation; reference for everyone |
| [postmortem-template.md](postmortem-template.md) | After every SEV1/SEV2 |

---

## Severity matrix

| Severity | Definition | Reaction SLA | Notification |
|---|---|---|---|
| **SEV1** | Site fully down OR payment broken OR data loss in progress OR security breach | **5 min** acknowledge, **30 min** mitigation start | Page on-call (Telegram critical) + ping CEO |
| **SEV2** | Partial outage (one host context, one provider, one feature class), >25% of users affected | **15 min** ack, **2 h** mitigation | Page on-call (Telegram warning) |
| **SEV3** | Degraded experience (slow, intermittent), <25% users, no data loss | **1 h** ack, next business day mitigation | Email digest, file ticket |
| **SEV4** | Cosmetic, single-user, can wait for next sprint | Best effort | File ticket |

Promote down (SEV1→SEV2) only after the underlying impact is gone, not when you're actively mitigating.

---

## On-call expectations

- Telegram chat `#ops-critical` (SEV1/SEV2) and `#ops-warnings` (SEV3) are checked at minimum hourly during business hours, immediately on Alertmanager page off-hours.
- 30-minute no-response → Alertmanager auto-escalates to secondary contact (see `on-call.md`).
- After SEV1/SEV2 resolution: blameless postmortem within 5 business days using `postmortem-template.md`. Filed in `docs/postmortems/YYYY-MM-DD-slug.md`.

## Tooling cheat sheet

| Need | Where |
|---|---|
| Live metrics | `https://grafana.qleex.com` (dashboards: Resilience, k6, Prom default) |
| Live logs | `https://grafana.qleex.com/explore` → Loki datasource |
| Errors / traces | `https://sentry.io/organizations/qleex/` |
| Alerts | `https://alerts.qleex.com` (Alertmanager) |
| Status page | `https://status.qleex.com` (Upptime + UptimeRobot mirror) |
| SSH | `ssh ubuntu@<vm-ip>` from admin IP only (security group whitelist) |
| Yandex Cloud | `https://console.cloud.yandex.ru/folders/<folder-id>` |
| T-Bank merchant | `https://business.tbank.ru` |

## Template

Every new runbook must follow this skeleton:

```markdown
# <Incident name>

**Severity default**: SEV<n>
**Owner**: ops on-call

## Symptoms

What an operator sees that proves this runbook is the right one.

## First 5 minutes (mitigation)

Numbered steps that stop the bleeding. NO root-cause analysis here —
just "stop user pain". If a feature flag exists, flip it.

## Diagnose

Where to look (Grafana panels, Loki queries, SQL probes) to confirm root cause.

## Fix

What to change to make it stop happening again.

## Verify

How to confirm the user-facing symptom is gone.

## Postmortem

Link to the postmortem-template entry to fill out.
```
