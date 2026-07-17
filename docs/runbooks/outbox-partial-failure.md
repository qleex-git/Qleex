# Runbook — Outbox partial-failure diagnosis

**Scope:** Wave 2c per-handler dedup is on (`app.outbox.per-handler-processing.enabled=true`). The outbox machinery now keeps per-handler progress in `outbox_handler_runs`. When one handler fails repeatedly while others succeed, this is the diagnostic + recovery path.

**Owners:** Backend on-call. Escalate to platform-team if the stuck handler is `BookingEmailSmsNotificationHandler` (Postbox dependency).

---

## 1. Symptom

- Grafana alert **`outbox-handler-stuck`** fires (PromQL: `outbox_handler_failure_total{transient="false"} > 0` over 5m, OR row-count of `outbox_handler_runs` with `processed_at IS NULL AND attempts >= 5`).
- Customer report: "I should have got a notification but didn't" — and a specific outbox event id can be traced from the audit log or Sentry breadcrumb.
- Sentry issue: `outbox.handler.failure` with `transient=false`.

## 2. Diagnose

### 2.1 Which handler is stuck?

```sql
SELECT
    handler_name,
    COUNT(*) AS stuck_count,
    MIN(last_attempted_at) AS oldest_attempt,
    MAX(attempts) AS max_attempts
FROM outbox_handler_runs
WHERE processed_at IS NULL
  AND attempts >= 5
GROUP BY handler_name
ORDER BY stuck_count DESC;
```

Expected: zero rows under steady state. Any row here means at least one event's worth of work is stalled on that specific handler.

### 2.2 Drill into one event

```sql
SELECT
    r.outbox_event_id,
    r.handler_name,
    r.attempts,
    r.last_error,
    r.last_attempted_at,
    e.event_type,
    e.aggregate_id,
    e.retry_count AS parent_retry_count
FROM outbox_handler_runs r
JOIN outbox_events e ON e.id = r.outbox_event_id
WHERE r.processed_at IS NULL
  AND r.attempts >= 5
ORDER BY r.last_attempted_at DESC
LIMIT 20;
```

`last_error` is the truncated exception message (512 chars). For the full stacktrace go to Sentry → filter by `outbox.handler.failure{handler="<HandlerName>"}`.

### 2.3 Is it transient or a code bug?

Look at the counter dimension:

```promql
rate(outbox_handler_failure_total{handler="<HandlerName>", transient="true"}[10m])
rate(outbox_handler_failure_total{handler="<HandlerName>", transient="false"}[10m])
```

- **`transient=true`** dominates: downstream dependency degraded (SES throttling, Postbox 5xx, Telegram timeout). Wait for the dependency to recover; the retry loop will self-heal up to `DEAD_LETTER_THRESHOLD` (10). Page the dependency owner if the rate doesn't drop within the SLO window.
- **`transient=false`** dominates: probably a bug. Look at the latest commit touching `<HandlerName>`. Roll back or hotfix; don't manual-replay yet — you'd just retrigger the bug.

## 3. Recover

### 3.1 Transient — retry cadence (V70 two-phase claim)

**A HANDLED handler failure retries automatically on the next ~5s tick** — the processor
clears `outbox_events.claimed_at` on a caught failure, so no manual action is needed for the
common transient case (a provider blip resolves within a couple of ticks). `claimed_at` stays
stamped ONLY when a processor CRASHES mid-event (the clear never commits); such a stuck event
is recovered once `claimed_at` ages past `app.outbox.claim-visibility-timeout-seconds`
(default **300s / 5 min**).

To force an immediate retry of a **stuck (crashed-mid-process)** event, or after clearing a
dead-letter (§3.2), clear the claim so it doesn't wait out the window:

```sql
UPDATE outbox_handler_runs
SET last_error = NULL, attempts = 0
WHERE outbox_event_id = '<EVENT_ID>'
  AND handler_name = '<HandlerName>'
  AND processed_at IS NULL;

-- Only needed for a crash-stuck event (claimed_at still set) — a normal failure already cleared it.
UPDATE outbox_events
SET claimed_at = NULL
WHERE id = '<EVENT_ID>' AND processed_at IS NULL AND dead_lettered_at IS NULL;
```

### 3.2 Bug fix landed — clear the run rows for affected events

After deploying a hotfix, the previously-stuck events still have non-null `attempts` rows. Reset so the next tick picks them up cleanly:

```sql
UPDATE outbox_handler_runs
SET last_error = NULL,
    attempts = 0,
    last_attempted_at = NULL
WHERE processed_at IS NULL
  AND handler_name = '<HandlerName>';
```

`outbox_events.retry_count` is shared across all handlers in the all-or-nothing days, but under per-handler dedup we only ever bump it when ALL remaining handlers fail. If parent `retry_count >= DEAD_LETTER_THRESHOLD` and the event was dead-lettered, you also need:

```sql
UPDATE outbox_events
SET dead_lettered_at = NULL,
    retry_count = 0,
    last_failed_at = NULL,
    last_error = NULL,
    claimed_at = NULL  -- post-H1: also clear the claim, else the event stays parked for the visibility window
WHERE id IN (
    SELECT outbox_event_id FROM outbox_handler_runs
    WHERE processed_at IS NULL AND handler_name = '<HandlerName>'
);
```

### 3.2.1 Save-failure double-execution caveat (per-channel)

The flag-on path orders side effects as `handler.handle()` → `save(run with processedAt)`. If the save throws after the handler succeeded (e.g. transient DB hiccup), the retry will re-run the handler. For the **Telegram** channel this is covered by `TelegramDeliveryDedup`'s `notification_deliveries` marker row, which is also persisted post-send — so a second outbox tick sees the prior marker and short-circuits.

For the **email** and **SMS** channels, the per-channel dedup row IS written inside `BookingEmailSmsNotificationHandler.handle` via `notification_deliveries`, but it's keyed on `(outbox_event_id, channel, user_id)` and is part of the same handler transaction. A DB hiccup precisely at the `outbox_handler_runs.save` step (after the email/SMS delivery row is committed) would leave the handler-runs row missing — the next retry checks the dedup row first and short-circuits the send, so no duplicate email/SMS, but the outbox event row will need a manual `retry_count = 0` to allow the parent event to complete.

Push (FCM/WebPush) follows the same `notification_deliveries` pattern as email/SMS and is also safe.

In short: the per-handler dedup table is a forward-progress signal for the OUTER outbox loop, not the only line of defence for at-most-once delivery — that's the per-channel `notification_deliveries` row. If a transient `outbox_handler_runs.save` failure deadlocks an event, follow §3.2 to clear `attempts` and let the retry succeed; the side effects won't double-fire.

### 3.3 Permanent failure — give up on this event

If the handler can never succeed (corrupt payload, deleted referenced row, etc.) and you don't want to keep retrying:

```sql
-- Mark the handler as "skipped permanently" so the parent event can complete.
UPDATE outbox_handler_runs
SET processed_at = NOW(),
    last_error = 'manual skip: <reason + ticket id>'
WHERE outbox_event_id = '<EVENT_ID>'
  AND handler_name = '<HandlerName>'
  AND processed_at IS NULL;
```

Document the skip in an incident ticket. The event will mark `processed_at` on its next tick.

## 4. Roll back Wave 2c

If the per-handler dedup itself is causing trouble (deadlock, unexpected duplicate-firing, etc.) and you want to revert to the all-or-nothing path:

```bash
# Flag off — `application-prod.yml` override
yc lockbox payload modify <secret-id> --key app.outbox.per-handler-processing.enabled --value false
kubectl rollout restart deployment/qleex
```

The new path goes dormant immediately. `outbox_handler_runs` rows are still written by previously-processed events but ignored by the legacy path. To clean up:

```bash
# Manual rollback SQL — drops the table. Only after the flag is off
# everywhere AND no operator is mid-flight a partial-success recovery.
psql -f src/main/resources/db/migration-rollback/V58_rollback.sql
```

## 5. Observability snapshot

| Metric | Label | Means |
|---|---|---|
| `outbox.handler.success` | handler, event_type | per-handler completion count |
| `outbox.handler.failure` | handler, event_type, transient, exception | per-handler failure count |
| `outbox.handler.dedup_skip` | handler, event_type | handler short-circuited because prior run succeeded |
| `outbox.handler.duration` | handler, event_type, outcome | timer; p95 SLO ≤ 1s for in-process, ≤ 5s for SES/Postbox legs |
| `outbox.processed` | (none) | parent-event completion count |
| `outbox.failed` | (none) | parent-event failure count (any handler failure) |
| `outbox.dead_lettered` | (none) | parent-event hit DEAD_LETTER_THRESHOLD (currently 10) |

Dashboard: `Grafana → Outbox`. Key panels: per-handler success/failure split, stuck-row count, dedup-skip rate (should be 0 unless an event is mid-retry).
