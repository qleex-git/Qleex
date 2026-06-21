# Pair-chat (direct master⇄client messaging) — operator runbook

**Batch-2 Increment-4** (shipped 2026-06-21, plan `glittery-sleeping-lemon.md`).
Pair-chat lets a master message an **existing** client directly, with **no
booking attached**, reusing the per-booking chat infra additively (nullable
`booking_chat_threads.booking_id` + a `(master_user_id, client_id)` relationship
key). Default **OFF** behind two flags.

## Flags (both default OFF — flip together)

| Flag | Where | Effect | How to change |
|---|---|---|---|
| `app.chat.pair-chat.enabled` (env `APP_CHAT_PAIR_CHAT_ENABLED`) | backend | **The kill-switch.** Hard-blocks all server send/open/read paths when false (404-equivalent `BusinessRuleException`), regardless of the frontend. | set in `.env.prod`, recreate the backend container |
| `NEXT_PUBLIC_PAIR_CHAT_ENABLED` | frontend | Shows the «Написать» button + bookingless inbox routing. **Build-time-inlined** → a flip needs a FE rebuild, NOT an env change. | rebuild + redeploy the FE image |
| `app.chat.pair-chat.max-initiations-per-day` (env `APP_CHAT_PAIR_CHAT_MAX_INITIATIONS`) | backend | Per-master cap on **distinct new** conversations opened per day (anti-spam). Default 20. | env + recreate |

## Disable immediately (kill-switch)

Set `APP_CHAT_PAIR_CHAT_ENABLED=false` and recreate the backend container. This
is the instant stop — every relationship send/open/read/report path server-side
starts returning «Раздел недоступен», even if a stale frontend still shows the
button. No FE rebuild required to *stop* it (only to hide the button). Existing
booking chats are unaffected.

## Endpoints (all under the backend, gated by the flag for bookingless threads)

- `POST /api/v1/app/masters/me/clients/{clientId}/chat` — master opens/continues; returns `{ threadId, message }`.
- `GET|POST /api/v1/app/chat/threads/{threadId}/messages`, `POST …/read`, `GET …/info` — both participants.
- `POST /api/v1/app/chat/threads/{threadId}/messages/{messageId}/report` — report → SAFETY ticket.
- Block/mute/pin/archive reuse `POST /api/v1/app/chat/threads/{id}/{block|unblock|mute|pin|archive}` —
  the `{id}` resolves as a booking-id (booking thread) OR a thread-id (pair thread).

## Observability

| Metric | Meaning |
|---|---|
| `pair_chat.initiate{result=created}` | a new relationship thread was opened |
| `pair_chat.initiate{result=reused}` | message into an existing relationship thread |
| `pair_chat.initiate{result=denied}` | no prior-relationship / blocked → 403 |
| `pair_chat.initiate{result=rate_limited}` | per-master daily cap hit |
| `pair_chat.report` | a pair-chat message was reported |
| `chat.inbox.truncated` | a user's inbox exceeded the 500-thread fetch cap (older threads dropped) |

Audit action `CHAT_PAIR_INITIATED` is written once per newly-opened thread
(metadata: `{masterProfileId, clientId}` — **never** the message body).

Suggested alert thresholds **before** any canary: a sustained spike in
`pair_chat.initiate{result=denied|rate_limited}` (abuse probing) and any
non-zero `chat.inbox.truncated` (a real user is losing conversations).

## Handle a complaint / Роскомнадзор request

A client (or master) reporting a pair-chat message creates a **SAFETY**
`SupportTicket` linked via `support_tickets.thread_id` (no booking). It surfaces
in the normal admin support queue. While the ticket is `OPEN`/`IN_PROGRESS` the
reported message is **protected from the retention purge** (the monthly chat
retention job excludes threads referenced by an open thread-linked ticket).
Resolve the ticket to let retention reclaim the message on the next run.

## Erase a client's pair-chat data (152-ФЗ right to erasure)

- **Full user erasure** already cascades: deleting the `users` row removes the
  user's relationship threads (V38 `master_user_id`/`client_id` FKs are
  `ON DELETE CASCADE`), and each thread's messages cascade
  (`chat_messages.thread_id … ON DELETE CASCADE`). Open tickets survive with
  `thread_id` nulled (`ON DELETE SET NULL`); their text snapshot is self-contained.
- **One conversation only** (a single master↔client pair, keep the accounts):

  ```sql
  -- find the relationship thread (bookingless) for the pair
  SELECT id FROM booking_chat_threads
  WHERE booking_id IS NULL AND master_user_id = :masterUserId AND client_id = :clientUserId;

  -- deleting it cascades chat_messages; any open ticket keeps a nulled thread_id
  DELETE FROM booking_chat_threads WHERE id = :threadId;
  ```

  This touches **only** the bookingless relationship thread — booking chats for
  the same pair (separate rows with a non-null `booking_id`) are untouched.

## Retention

Relationship messages inherit the global chat TTL
(`app.chat.retention.messages-days`, default **730**), purged by the monthly
`ChatRetentionScheduler` cron — the same job and cutoff as booking messages.
The purge spares any message whose thread has an OPEN/IN_PROGRESS support ticket
(by booking **or** by `thread_id`). The scheduler runs regardless of the
pair-chat flag, so messages still expire after a flag-ON→OFF cycle.

## Pre-flag-ON release gate (do NOT enable until done)

1. **152-ФЗ consent** — the registration PD-consent (`legal/pd-consent` §3) now
   enumerates «Переписка между мастером и клиентом» as a contract-basis service
   purpose (152-ФЗ ст.6 ч.1 п.5, no separate consent — same theory as service
   notifications). Confirm the deployed FE serves the updated text before flip.
2. **Retention TTL** — covered (730-day global TTL applies; reported messages
   protected). No action beyond confirming the cron is live.
3. **Kill-switch** — `app.chat.pair-chat.enabled` is `@ConfigurationProperties`
   (restart/recreate-bound). The flip path is "edit `.env.prod` + recreate",
   not hot-reload; budget a container recreate, not a config-server push.
