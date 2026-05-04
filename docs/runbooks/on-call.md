# On-call

How on-call works at Qleex.

## Schedule

**Phase 1 (single-engineer)**: founder/lead engineer is primary on-call 24/7.
**Phase 2 (≥2 engineers)**: weekly rotation Mon 10:00 → Mon 10:00 Moscow time.

Rotation calendar lives in `docs/on-call-rotation.md` (TODO when team grows beyond 1).

## Coverage hours

- **Business hours (Mon-Fri 09:00-21:00 Moscow)**: ack alerts within 15 min.
- **Off-hours**: ack SEV1/SEV2 within 30 min; SEV3 next business day.
- **Holidays**: same as off-hours by default; explicit handover documented in rotation calendar.

## Escalation

Alertmanager routes:
- **SEV1/SEV2 critical** → primary on-call Telegram (`#ops-critical`) + SMS via TG Gateway.
- **SEV2 warning / SEV3** → `#ops-warnings` Telegram only.
- **30 min no-ack on critical** → secondary contact (email + Telegram DM).
- **60 min no-ack** → leadership notification (CEO).

If primary on-call cannot respond (sick, unavailable):
1. Notify in `#ops` ASAP — secondary picks up.
2. Document the swap in rotation calendar.

## Acknowledging an alert

1. Receive Telegram notification with link to firing alert.
2. Click into Alertmanager → "Silence" or "ACK" the alert with a comment ("investigating", ETA).
3. Begin runbook (the alert annotation should link to the right one).
4. Post in `#ops-critical`: "ACK <alert>, on it" with timestamp.

## During an incident

| Role | Responsibility |
|---|---|
| **On-call** (you) | Drive mitigation, communicate, drive postmortem |
| **Stakeholder lead** | Decide business impact, customer comm |
| **Subject matter** | Pulled in if specific component (e.g. payments lead for T-Bank issues) |

For SEV1: every 30 min update in `#ops-critical` even if "still investigating, no progress". Silence = panic.

## Handover

When your shift ends:
1. Update `docs/on-call-rotation.md` with any open incidents.
2. Brief incoming on-call on Telegram DM:
   - Open alerts (silenced or active)
   - Recent deploys / known-fragile areas
   - Anything unusual you noticed
3. Confirm receipt before going off-shift.

## Tooling cheat sheet

```sh
# SSH to prod VM (admin IP only — security group whitelist)
ssh ubuntu@<prod-vm-ip>

# Tail backend logs
docker compose logs -f backend | jq -R 'try fromjson catch .'

# Check container health
docker compose -f docker-compose.prod.yml ps

# Restart a single service
docker compose -f docker-compose.prod.yml restart backend

# Fetch fresh secrets (after Lockbox rotation)
bash deploy/scripts/fetch-secrets.sh > /etc/qleex/.env.prod

# Rollback (see deploy-rollback.md)
bash deploy/scripts/rollback.sh <previous-sha>

# Smoke test
bash deploy/scripts/smoke-test.sh
```

Browser bookmarks for on-call:
- Grafana dashboards: https://grafana.qleex.com
- Alertmanager: https://alerts.qleex.com
- Sentry: https://sentry.io/organizations/qleex/
- Status page: https://status.qleex.com
- Yandex Cloud console: https://console.cloud.yandex.ru
- T-Bank merchant: https://business.tbank.ru
- BotFather: Telegram chat with @BotFather

## Wellbeing

- Don't sit on an unresolved SEV1 for >2 hours alone — call in help.
- After a SEV1 resolution, take the rest of the day; postmortem can wait until tomorrow.
- We do blameless postmortems. Mistakes are expected; concealment isn't.
