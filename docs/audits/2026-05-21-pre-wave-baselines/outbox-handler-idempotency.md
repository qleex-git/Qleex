# Outbox handler idempotency review (Wave 2c gate)

Captured 2026-05-21 by Explore agent reading 11 DomainEventHandler implementations.

## TL;DR — Wave 2c is BLOCKED until 6 handlers are made idempotent

Per-handler dedup (V58 in Wave 2c) means each handler may be retried independently when one fails. Replay of a non-idempotent handler will trigger double-send / double-write. **6 of 11 handlers fail this safety check.** Wave 2c can either:

- **Option A (recommended):** insert new sub-wave **2b.5 — outbox handler idempotency hardening** between Wave 2b and Wave 2c. Fix the 6 handlers, ship behind no flag (idempotency is always better even before Wave 2c), then Wave 2c lands the V58 dedup table.
- **Option B:** ship V58 dedup table + flag but keep flag `false` until handlers are fixed. Wave 2c claims "feature gate", actual semantic change waits for Wave 2c.5. Adds bookkeeping risk.

**Decision: Option A.** Plan amended below.

## Full table

| Handler | File:Line | External Side Effect | DB Write | Idempotency Guard | Verdict |
|---|---|---|---|---|---|
| BookingNotificationHandler | `common/outbox/BookingNotificationHandler.kt:18` | Telegram NotificationService.sendToMasterWithLink/sendToClientWithLink | NONE | **NONE** | **UNSAFE** |
| NotificationInboxHandler | `common/outbox/NotificationInboxHandler.kt:20` | NONE | INSERT inbox_notifications | inboxService.create appears idempotent on (recipientId, type, entityId) — **no explicit constraint** | **NEEDS VERIFICATION** |
| BookingEmailSmsNotificationHandler | `notifications/handler/BookingEmailSmsNotificationHandler.kt:50` | SES email, Twilio SMS | INSERT notification_deliveries | `existsByOutboxEventIdAndChannelAndUserId` line 506 | **SAFE** |
| BookingPushNotificationHandler | `notifications/handler/BookingPushNotificationHandler.kt:28` | FCM/WebPush | INSERT notification_deliveries | `existsByOutboxEventIdAndChannelAndUserId` line 98 | **SAFE** |
| ChatNotificationHandler (Telegram leg) | `notifications/handler/ChatNotificationHandler.kt:31` | Telegram sendRawTelegram + FCM | INSERT inbox + notification_deliveries (push) | Push: guarded line 117. **Telegram: Redis 5-min debounce key (expires!) = race window** | **UNSAFE** |
| GiftCardNotificationHandler | `notifications/handler/GiftCardNotificationHandler.kt:60` | SES email (anon recipient) | NONE | `existsByOutboxEventIdAndChannel` line 91 | **SAFE** |
| WaitlistEventHandler | `waitlist/WaitlistEventHandler.kt:15` | NONE | UPDATE waitlist evaluation (via service) | NONE | **NEEDS VERIFICATION** (evaluateWaitlistForDate idempotent?) |
| WaitlistNotificationHandler (inbox+TG) | `waitlist/WaitlistNotificationHandler.kt:35` | Telegram, FCM, lifecycle email | INSERT inbox + notification_deliveries | Push: line 96, Email: line 175. **Inbox: NONE. Telegram: NONE** | **UNSAFE** |
| RebookNotificationHandler | `retention/RebookNotificationHandler.kt:31` | Telegram, FCM | INSERT inbox + notification_deliveries (push) | Push: line 87. **Inbox: NONE. Telegram: NONE** | **UNSAFE** |
| FavoriteNotificationHandler | `favorites/FavoriteNotificationHandler.kt:12` | Telegram milestone notification | NONE | **NONE** | **UNSAFE** |
| ImageProcessingHandler | `masters/ImageProcessingHandler.kt:21` | S3 thumbnail/medium upload | UPDATE portfolio_photos (thumb URL, mod status) | **NONE** | **UNSAFE** |

## Handlers to fix in Wave 2b.5 (insert между Wave 2b и 2c)

### 1. BookingNotificationHandler — Telegram dedup

Add `notification_deliveries` row with `channel = TELEGRAM` for outbox-event Telegram pushes. Guard with same `existsByOutboxEventIdAndChannelAndUserId` pattern.

### 2. ChatNotificationHandler Telegram leg

Replace Redis debounce-key (5-min TTL) with persistent `notification_deliveries.channel = TELEGRAM` row. The Redis debounce is for **rate-limiting** (one TG message per N seconds), not idempotency. Two separate guards needed.

### 3-4. WaitlistNotificationHandler + RebookNotificationHandler — inbox + Telegram dedup

Add `existsByEventIdAndType` check before `inboxService.create(...)`. Add Telegram dedup row.

Inbox dedup может потребовать V58.5 миграцию — добавить `outbox_event_id UUID` column + UNIQUE constraint на `(outbox_event_id, type, recipient_id)` к `inbox_notifications`. (Или существующий natural-key constraint — verify in V52+ migrations.)

### 5. FavoriteNotificationHandler — Telegram dedup

Same pattern as #1.

### 6. ImageProcessingHandler — S3 + DB dedup

Trickiest one. S3 upload is **not** truly idempotent (uploading same key twice replaces, OK; but if compute is expensive, wasteful). Two layers:
1. **DB-level:** check `portfolio_photos.moderation_status != 'PROCESSING'` before starting. If already `READY` / `MODERATION_REJECTED` — skip.
2. **S3-level:** key includes deterministic suffix (`{photo_id}/thumb.jpg`); upload is idempotent (S3 PUT overwrites). Cost = compute, not correctness.

Net: **add early-exit if portfolio_photos.thumbnailUrl IS NOT NULL** before compute + S3 PUT.

## Two NEEDS VERIFICATION items

- **NotificationInboxHandler:** read `inboxService.create(...)` impl, check для UNIQUE constraint or pre-check
- **WaitlistEventHandler:** read `waitlistService.evaluateWaitlistForDate(...)` impl, check for "already evaluated this date" guard

Both checks deferred to Wave 2b.5 sub-wave; safe assumption is they need explicit guard if not already present.

## Wave 2 plan amendment (apply at Wave 2b.5 start)

```
Wave 2a — Backend correctness (Clock + analyticsExecutor + scheduler + Tip)
Wave 2b — Outbox per-handler observability (no semantic change)
Wave 2b.5 — Outbox handler idempotency hardening (NEW; fixes 6 + verifies 2)
Wave 2c — V58 outbox_handler_runs + flag-gated per-handler dedup
```

Adds ~3-4h to Wave 2 sequence. Mandatory before Wave 2c flag flip.
