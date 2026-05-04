# Telegram bot down

**Severity default**: SEV2 (notifications not delivered, but bookings still work via web)
**Owner**: ops on-call

## Symptoms

- Alertmanager: `outbox_failed_total > 0.5/s` on `notification.telegram.*` events
- Sentry: `TelegramBotClient` HTTP 5xx, `429 Too Many Requests`, or `Conflict: terminated by other getUpdates request`
- User report: "Не приходят уведомления", "Бот не отвечает на /start"
- BotFather chat → "Bot is offline" indicator (no recent activity)

## First 5 minutes (mitigation)

1. **Identify which bot**: `@QleexBot` (client) or `@QleexProBot` (master).
2. **Probe Bot API directly**:
   ```sh
   curl -fsS "https://api.telegram.org/bot$TELEGRAM_CLIENT_BOT_TOKEN/getMe" | jq .
   # OK = bot is reachable and token valid
   # 401 = token revoked / invalid
   # 5xx = Telegram-side outage
   ```
3. **Check leader election (BotPollerLeaderElection — F46)**:
   ```sh
   # Lock keys follow `bot:polling:<name>` — see BotPollerLeaderElection.lockKey()
   redis-cli -h <host> get bot:polling:client
   redis-cli -h <host> ttl bot:polling:client
   # TTL should stay between 30 and 60s; stuck near 60s without refresh →
   # leader holder is dead/stuck (refresh interval is 20s, TTL is 60s).
   ```
   The lock value is a per-JVM token (`instanceToken`) — release respects ownership via Lua script, so you cannot accidentally drop another pod's lock with a `DEL`. To force-release manually after confirming the holder is dead:
   ```sh
   redis-cli -h <host> del bot:polling:client    # client bot
   redis-cli -h <host> del bot:polling:master    # master bot
   # Backend will re-acquire on next refresh tick (~20s)
   ```
4. **Conflict 409 (`terminated by other getUpdates`)**: indicates two pollers — usually lingering process from old deploy. Check:
   ```sh
   ps aux | grep -E "TelegramUpdatePoller|java" | grep -v grep
   docker compose ps backend
   ```
   Kill any orphaned JVM not tracked by Docker.
5. **429 rate-limit**: F45 RateLimiter caps us at 25/sec per bot. If we're hitting Telegram's 30/sec limit, RateLimiter is correctly delaying. Wait it out; check why we burst (likely fan-out from outbox lag).

## Diagnose

| Symptom | Likely cause |
|---|---|
| Both bots silent simultaneously | Telegram API outage (rare — global) OR Redis down (lock can't be held) |
| One bot silent, other OK | Token revoked OR per-bot rate-limit (29/sec is uncommon at our scale) |
| Polling logs but no notifications | Outbox processor jammed; check `outbox_failed_total`, `outbox_dead_lettered_total` |
| `sendMessage` returns 400 `chat not found` | User blocked the bot OR `telegram_chat_id` stale; expected user-by-user, log+swallow |
| `sendMessage` 403 `bot blocked by user` | Same — log, mark `user.telegram_chat_id_blocked_at`, stop sending |

Notification queue depth (real columns: `channel` ∈ EMAIL/SMS/PUSH, `event_type` is the domain event, `status` ∈ PENDING/SENT/FAILED/SKIPPED):
```sql
SELECT channel, event_type, status, count(*)
FROM notification_deliveries
WHERE created_at > now() - interval '1 hour'
GROUP BY channel, event_type, status
ORDER BY count(*) DESC;
```

If FAILED rows accumulate → systemic problem. The PERMANENT-class is the worst (no further retry). Investigate top reasons:
```sql
SELECT channel, event_type, failure_class, error_message, count(*)
FROM notification_deliveries
WHERE status = 'FAILED'
  AND failure_class = 'PERMANENT'
  AND failed_at > now() - interval '24 hours'
GROUP BY channel, event_type, failure_class, error_message
ORDER BY count(*) DESC
LIMIT 20;
```

Outbox-side dead-letter (separate, applies to all event types not just notifications):
```sql
SELECT event_type, last_error, count(*)
FROM outbox_events
WHERE dead_lettered_at IS NOT NULL
  AND dead_lettered_at > now() - interval '24 hours'
GROUP BY event_type, last_error
ORDER BY count(*) DESC
LIMIT 20;
```

## Fix

- **Token revoked**: revoke + re-issue via BotFather, update Lockbox secret, redeploy. Document in postmortem (who/why).
- **Leader-lock stale**: forced delete (above). Permanent fix — investigate why holder didn't release (crash without finally-block?).
- **Outbox jammed**: see `database-down.md` if DB-side, otherwise inspect retry counts in outbox table; advance via admin endpoint if needed.
- **Telegram-API outage**: nothing to do; outbox retains undelivered events for retry; users will catch up.

## Verify

1. `getMe` returns 200 with bot info.
2. Trigger a real domain event end-to-end — easiest path is to make a test booking from a seeded account and watch the outbox → `notification_deliveries` row land with `status='SENT'`:
   ```sql
   SELECT id, channel, event_type, status, sent_at, error_message
   FROM notification_deliveries
   WHERE user_id = '<test-user-id>'
   ORDER BY created_at DESC LIMIT 5;
   ```
   (No dedicated `/admin/notifications/test` endpoint exists today — use real flow.)
3. Outbox lag draining: `outbox_processed_total` rate >> `outbox_failed_total` rate.
4. No `429` for 5 min.

## Postmortem

File if outage > 30 min OR > 100 missed notifications. Track separately: client bot vs master bot — they have independent failure modes (master bot used less, less load, 429 rare).
