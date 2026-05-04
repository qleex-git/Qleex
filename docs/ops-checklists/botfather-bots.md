# Telegram BotFather — both bots

**I-block**: I27-2 + I27-3
**Effort**: ~30 min for both
**Pre-requisites**: Telegram account, MiniApp URLs deployed and reachable
**Cost**: free

Qleex uses **two** separate Telegram bots:
- `@QleexBot` — client-facing (booking notifications, OTP login, /start)
- `@QleexProBot` — master-facing (incoming-booking pings, daily summary)

They share token-issuance procedure but live on different chats and
must NEVER share tokens.

## Pre-flight

- [ ] Decide WHO owns the @BotFather chat — the founder's account by
      default. Treat that account like a credential: 2FA mandatory,
      device list reviewed quarterly.
- [ ] Frontend MiniApp deployed at `https://qleex.com` (client) and
      `https://master.qleex.com` (master). Both must serve `200 OK`
      and be HTTPS-only — Telegram refuses HTTP.
- [ ] Bot username preferences:
      - Client: `QleexBot` (preferred) → fallback `QleexAppBot` if taken
      - Master: `QleexProBot` (preferred) → fallback `QleexMasterBot`

## Walkthrough — for EACH bot

Repeat the steps below twice — once per bot. Don't reuse names or
descriptions; users see the difference.

### Step 1 — create the bot

1. Open Telegram → search `@BotFather` → `/start`.
2. Send `/newbot`.
3. **Name** (display): `Qleex` for client OR `Qleex Pro` for master.
4. **Username** (handle): `QleexBot` OR `QleexProBot` — must end with `bot`.
5. BotFather replies with the access token. **Save it immediately**
   into `1Password` (or your secret manager) — you can re-issue but
   not re-fetch.

### Step 2 — configure WebApp menu button

1. `/mybots` → select bot → **Bot Settings → Menu Button → Edit Menu Button URL**.
2. Set URL:
   - Client bot: `https://qleex.com`
   - Master bot: `https://master.qleex.com`
3. Set button text: "Открыть Qleex" / "Кабинет мастера".

### Step 3 — set description and About

1. **Bot Settings → Edit Description** (shown at chat top):
   - Client: "Qleex — быстрая запись к мастерам красоты. Оплата сразу, бронь подтверждается мгновенно."
   - Master: "Qleex Pro — кабинет мастера. Уведомления о новых записях, расписание, выплаты."
2. **Edit About** (shown in profile preview, ≤120 chars):
   - Client: "Запись к мастерам красоты"
   - Master: "Кабинет мастера Qleex"

### Step 4 — privacy mode + group privacy

1. **Bot Settings → Group Privacy → Enable** — bot only sees messages
   addressed to it (`/command` or @mention). Default-on, but verify.
2. **Allow Groups** → DISABLED unless explicit business need.

### Step 5 — set commands menu

`/setcommands` for each bot:

```
# Client bot (@QleexBot):
start - Начать или восстановить сессию
help - Поддержка

# Master bot (@QleexProBot):
start - Связать аккаунт мастера
today - Записи на сегодня
help - Поддержка
```

### Step 6 — disable inline mode

`/setinline` → answer "no inline" — we don't use inline queries.

### Step 7 — set bot pic + cover

Upload via `/setuserpic` and `/setdescription` (cover is the same picture). Use brand assets at 640×640px PNG.

## Map results to env vars

For BOTH bots:

| BotFather output | `.env.prod` / Lockbox key |
|---|---|
| @QleexBot token | `TELEGRAM_CLIENT_BOT_TOKEN` |
| @QleexBot username | `TELEGRAM_CLIENT_BOT_USERNAME=QleexBot` |
| Client MiniApp URL | `TELEGRAM_CLIENT_MINI_APP_URL=https://qleex.com` |
| @QleexProBot token | `TELEGRAM_MASTER_BOT_TOKEN` |
| @QleexProBot username | `TELEGRAM_MASTER_BOT_USERNAME=QleexProBot` |
| Master MiniApp URL | `TELEGRAM_MASTER_MINI_APP_URL=https://master.qleex.com` |

## Verification

```bash
# 1. Token validity
curl -fsS "https://api.telegram.org/bot${TELEGRAM_CLIENT_BOT_TOKEN}/getMe" | jq .
curl -fsS "https://api.telegram.org/bot${TELEGRAM_MASTER_BOT_TOKEN}/getMe" | jq .
# Expected: {"ok":true,"result":{"username":"QleexBot",...}}

# 2. WebApp button works
# Open Telegram → @QleexBot → tap menu button → MiniApp opens to
# qleex.com inside Telegram. Same for @QleexProBot → master.qleex.com.

# 3. /start round-trip
# Send /start to @QleexBot — bot replies with welcome.
# Backend logs: "Received Telegram update for botName=client, chatId=..."

# 4. After backend env is wired, test deep-link:
#    POST /api/v1/auth/telegram/intent → returns deepLink
#    Open the deepLink in browser → opens Telegram with /start link_<token>
#    Bot sends OTP → enter on /api/v1/auth/telegram/verify
```

## Common pitfalls

- **Username taken**: BotFather rejects with "Sorry, this username
  is already taken". Pick the fallback. Don't try `Qleex_Bot` —
  underscores look like a typosquat.
- **Two pollers**: if you accidentally run two backend instances
  polling the same bot, Telegram returns
  `Conflict: terminated by other getUpdates request` (HTTP 409).
  This is what `BotPollerLeaderElection` (F46) prevents in prod.
  Local dev: stop one process.
- **Token leaked**: if you accidentally commit a token, BotFather
  has `/revoke` — generates a new token, invalidates the old. Do
  this within minutes — leaked tokens get scraped by bots within
  hours. `docs/secrets-rotation.md` documents the procedure.
- **MiniApp URL wrong domain**: Telegram caches the URL on the
  client for ~10 min. After changing it via BotFather, force-quit
  Telegram + reopen, OR wait.
- **`/setjoingroups`**: if you accidentally enable, the bot gets
  added to random group chats and DDoSes itself with messages.
  Keep DISABLED.

## Rotation

Per `docs/secrets-rotation.md` "TELEGRAM bot tokens":
- Annual hygiene rotation OR within 1h of any leak signal.
- BotFather `/revoke` is instant (no overlap window).
- Update `terraform.tfvars` → `tofu apply` → fetch-secrets → restart
  backend (poller picks up new token automatically).

## See also

- [`docs/runbooks/telegram-bot-down.md`](../runbooks/telegram-bot-down.md)
- BotFather: `@BotFather` in Telegram
- Telegram Bot API: https://core.telegram.org/bots/api
- MiniApp docs: https://core.telegram.org/bots/webapps
