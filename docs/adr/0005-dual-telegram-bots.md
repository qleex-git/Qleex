# 0005. Two Telegram bots — `@QleexBot` (client) + `@QleexProBot` (master)

Date: 2026-04-05
Status: Accepted

## Context

Telegram is our primary auth + notification channel. Initially we ran one
bot (`@QleexBot`) for both clients and masters. That had three problems:

1. **Role confusion**. A user who started as a CLIENT and later upgraded to
   MASTER got both client and master notifications in one chat — no way to
   filter or mute one role.
2. **Branding mismatch**. The bot description, profile picture, and `/start`
   onboarding message had to be either generic-for-everyone or biased
   towards one role.
3. **Permissions surface**. The bot's command list (`/start`, `/help`,
   `/bookings`, `/clients`, `/payouts`) is role-specific — clients don't
   need `/payouts`, masters don't need `/help with picking a master`.

## Decision

Two production bots:

- **`@QleexBot`** — client-facing. Onboarding, bookings, reminders, support.
- **`@QleexProBot`** — master-facing. New booking alerts, payouts, client
  list, admin commands.

A user with both roles links both bots — each via its own deep-link OTP
flow. The backend keeps `users.telegram_chat_id` (client) and
`users.master_telegram_chat_id` separately.

`I25` shipped this in `7f9b0ce` + `69513e3` (2026-04-05).

## Consequences

**Easier:**
- Notifications are role-scoped by default — we don't need to template
  "Hello, MASTER" messages.
- Each bot has a tight command list and onboarding script.
- Webhook routing is trivial — different `bot_token` → different handler.

**Harder:**
- Two `BOT_TOKEN` env vars to manage (one per environment × two bots).
- Status-page synthetic monitoring needs a third independent bot
  (`@QleexAlertsBot`) so a regression in either prod bot doesn't also
  silence its own alert.

**Traded off:**
- Users who set up both have to scan two QR codes. We could have unified the
  flow with a "primary bot picks the secondary" handoff — chose simplicity
  instead. Accept the extra friction; both tokens live in `.env.prod` and
  in Yandex Lockbox.
