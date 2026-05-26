# Notifications — quiet-hours + per-category opt-out

**Stage 5** (shipped 2026-05-26, plan `snazzy-swinging-river.md`).

## What's wired

Three new gates on outbound notifications, ordered as algorithm in
`NotificationDispatchService.shouldDispatch` /
`shouldDispatchPolicy`:

1. **Channel-off** — user toggled email / SMS / push off in
   `/profile/notifications`. Respected for every type including
   transactional. Security-grade alerts (NEW_DEVICE_LOGIN, password /
   email / phone / identity change-alerts) bypass dispatch entirely via
   `LifecycleEmailService.send*` direct calls (path B), so they cannot
   be silenced by a user toggling SMS off.
2. **T1 floor short-circuit** — `NotificationType.isSuppressible=false`
   (BOOKING_*, AUTO_*, TICKET_*) skips category + quiet-hours.
3. **Category opt-out** — `categories[suppressionCategory]=false` →
   drop. Also pre-filtered upstream by the producer scheduler
   (`AbandonedBookingScheduler`, `BirthdayScheduler`,
   `DailySummaryScheduler`, `AftercareScheduler`); dispatch is defence
   in depth.
4. **Quiet-hours window** — only for `canSuppressByQuietHours=true`
   types. REMINDER_24H + WAITLIST_AVAILABLE + CHAT_MESSAGE are
   intentionally NOT in this set (reviewer iteration-1 HIGH —
   appointment reminders must not silently drop).

## DB schema

- `user_notification_preferences` (V1, per-channel grain). UQ
  `(user_id, channel)`. Stage 5 did NOT touch this table.
- `user_notification_settings` (V71, user-level singleton). PK
  `user_id`, columns `quiet_hours_start TIME`, `quiet_hours_end TIME`,
  `quiet_hours_tz TEXT`. CHECK constraint: all three NULL together OR
  all three NOT NULL together.
- `notification_category_opt_outs` (pre-existing). One row per
  (user_id, category) that the user opted out of.

## Adoption + suppression metrics

PromQL queries to drop into Grafana panels:

```promql
# Routine suppression rate by reason (last 5m).
sum by (reason, channel, type) (
  rate(notification_suppression_dropped_total[5m])
)

# Pass-through rate (matches sender-side `notification.email.sent`
# divided by recipient eligibility — useful for spotting overshoot
# where dispatch passes but the actual send fails).
sum by (channel, type) (
  rate(notification_dispatch_passed_total[5m])
)

# Quiet-hours adoption (counter increments only when a user is
# actually inside their window — proxy for "active quiet-hours").
sum(rate(notification_suppression_dropped_total{reason="QUIET_HOURS"}[1h]))
```

PostgreSQL query for direct adoption counting:

```sql
-- How many users have set quiet hours (atomic NOT NULL on all three).
SELECT COUNT(*) FILTER (WHERE quiet_hours_start IS NOT NULL) AS users_with_quiet_hours,
       COUNT(*) AS total_rows
FROM user_notification_settings;

-- Most common quiet-hours configurations.
SELECT quiet_hours_start, quiet_hours_end, quiet_hours_tz, COUNT(*)
FROM user_notification_settings
WHERE quiet_hours_start IS NOT NULL
GROUP BY 1, 2, 3
ORDER BY 4 DESC
LIMIT 20;

-- Category opt-out distribution.
SELECT category, COUNT(*)
FROM notification_category_opt_outs
GROUP BY category
ORDER BY 2 DESC;
```

## Alerts

- **Spike in `notification.suppression.dropped{reason=CHANNEL_OFF}`** —
  if rate jumps 5×, suspect a regression in
  `NotificationPreferenceService.upsertPreference` (mass user
  preference flips). Grep audit log for `notification.preference.set`
  bursts.
- **Spike in `reason=QUIET_HOURS`** during normal business hours —
  suspect a tz-parsing bug (an invalid IANA string in the DB row would
  fail-open / skip the check; a valid-but-wrong string e.g. UTC for a
  Moscow user would drop everything daytime). Run the "Most common
  quiet-hours configurations" query above.
- **Zero `notification.dispatch.passed{type=BOOKING_CONFIRMED}` over
  30 min during business hours** — suspect dispatch chokepoint is
  rejecting all booking confirmations. Check
  `BookingEmailSmsNotificationHandler.deliverChannel` algorithm
  short-circuit.

## Common operator tasks

### "User says they're not getting promo emails"

1. Check `notification_preferences` for the user's EMAIL channel:
   `SELECT enabled FROM user_notification_preferences WHERE user_id=$1 AND channel='EMAIL';`
2. Check category opt-out:
   `SELECT category FROM notification_category_opt_outs WHERE user_id=$1;`
3. Check quiet-hours (could still drop a campaign send if it fired at
   night — but campaigns avoid quiet hours by default once the user is
   inside the §11.5 dispatcher schedule):
   `SELECT * FROM user_notification_settings WHERE user_id=$1;`
4. Check the dispatch metric for the user — the labelled counter
   doesn't carry per-user breakdown for cardinality reasons; instead
   re-run a test campaign in shadow mode.

### "Operator wants to disable quiet-hours for a user"

`DELETE` the row in `user_notification_settings` OR
`UPDATE user_notification_settings SET quiet_hours_start=NULL,
quiet_hours_end=NULL, quiet_hours_tz=NULL, updated_at=now() WHERE user_id=$1;`.
The atomic CHECK constraint enforces the all-null-or-all-set rule.

### "User asks for data export — what about quiet-hours?"

`DataExportCollector` includes `notificationSettings` + the full
`notificationCategoryOptOuts` list since Stage 5 (schemaVersion 3).
152-ФЗ ст.14 satisfied.

### "User deletes account — what about quiet-hours?"

`AccountDeletionService.finalizeOne` purges all three tables
(user_notification_preferences + user_notification_settings +
notification_category_opt_outs) explicitly. 152-ФЗ ст.21 §1 satisfied.

## Rollback

The dispatch service is purely additive — it never overrides existing
channel-off / suppression-list / kill-switch gates. A full rollback is:

1. Revert the merge containing `NotificationDispatchService` wire-in
   at `BookingEmailSmsNotificationHandler` (commit `c01e1bf4`).
2. The Stage 5 schema (V71) can stay — no behaviour change without
   the wire-in.
3. NotificationPreferences DTO drops `quietHours` + `categories` from
   the read shape — coordinate with FE deploy (FE will tolerate
   `undefined` gracefully but tests may need re-flexing).

## See also

- `~/.claude/rules/common/email-templating.md` — the 8-header /
  kill-switch / consent invariants that compliant senders enforce.
  Dispatch must NEVER bypass them.
- `docs/runbooks/email-campaigns-flag-on-progress.md` — §11.5 campaign
  consent gate (`AudienceSpec`). Stage 5 dispatch adds user-preference
  restriction on top; campaigns own marketing-consent.
- Plan: `~/.claude/plans/snazzy-swinging-river.md` §STAGE 5.
