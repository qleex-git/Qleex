# Secrets Rotation Playbook

> **Status**: code DONE 2026-04-28 (W3.1) для JWT dual-key. Database/S3/Telegram bot tokens — ручная процедура (TODO infra-plan I30 после Lockbox).

## Принципы

1. **Никогда** не делать «стоп-rotate-старт» — все секреты ротируются с overlap window, чтобы активные сессии не инвалидировались.
2. Ротация — **без даунтайма**. Если секрет нельзя ротировать без даунтайма — это архитектурный bug, не оперативный.
3. Каждая ротация логируется в audit_events с действием `SECRET_ROTATED` и meta `{kind: "JWT|DB|S3|...", rotated_by: <admin_id>, ts}`.
4. Старый секрет **должен быть** деактивирован после grace window — иначе compromise stays.

---

## JWT_SECRET — dual-key rotation

### Архитектура

`JwtService` поддерживает **primary** (`app.jwt.secret` / env `JWT_SECRET`) и опциональный **secondary** (`app.jwt.secondary-secret` / `JWT_SECONDARY_SECRET`):

- **Issue** (`generateAccessToken`): всегда подписывается primary.
- **Verify** (`extractClaims`): пробуется primary → при `SignatureException` И secondary не пуст → пробуется secondary.
- **Expired/malformed токены** не fallback на secondary (secondary расширяет только signing key set, не TTL).

### Grace window

| Артефакт | TTL | Минимальный grace |
|----------|-----|-------------------|
| Access token | 15 мин (clients) / 5 мин (staff) | 30 мин |
| Refresh token | 30 дней | 30 дней |

**Минимальный grace window для полной ротации = 30 дней + 1 день буфер = 31 день.**

### Процедура

#### Phase 0 — Pre-rotation
1. Сгенерировать новый секрет: `openssl rand -base64 48`
2. Записать в Yandex Lockbox (после I30) или в `qleex-secrets` 1Password vault. Метаданные: `kind=JWT, generated_at, rotation_for_secret_id=<old-id>`.
3. Уведомить on-call: announce окно ротации (~31 день).

#### Phase 1 — Add secondary
1. Deploy с **двумя** env vars:
   ```
   JWT_SECRET=<NEW_SECRET>           # primary — выдаёт новые токены
   JWT_SECONDARY_SECRET=<OLD_SECRET> # secondary — verify старых токенов
   ```
2. Verify в логах: `JWT dual-key rotation enabled (verify falls back to secondary key)` появилось при старте.
3. Smoke test: текущая login session (выданная до ротации) должна продолжать работать; новый login должен выдать токен подписанный новым ключом.

#### Phase 2 — Wait for grace
Ждать **минимум 30 дней** (= max RT lifetime). За это время:
- Все active access tokens (15 мин TTL) истекут многократно.
- Refresh-flow при использовании RT выдаст новый AT, подписанный **primary** = новым ключом.
- К концу 30 дней все live tokens подписаны новым ключом.

Мониторить metric `jwt.secondary_verifications_total` (инкрементируется в
`JwtService.extractClaims` на каждом успешном secondary-fallback) — должен падать к нулю.

#### Phase 3 — Remove secondary
1. Deploy с **одним** env var:
   ```
   JWT_SECRET=<NEW_SECRET>
   # JWT_SECONDARY_SECRET unset
   ```
2. Verify в логах: «dual-key rotation» сообщение **не появилось**.
3. Удалить старый секрет из Lockbox (mark deleted, сохранить metadata в audit-trail). Старый ключ теперь полностью deprovisioned.

### Аварийная rotation (compromise)

Если есть подозрение что primary скомпрометирован:

1. **Немедленно** Phase 1 deploy с новым primary, скомпрометированный → secondary.
2. Через **5 минут** (= staff AT TTL) — Phase 3 deploy: secondary удалён. Все active sessions с compromised key invalidated. Пользователи переавторизуются.
3. Метрика: spike в `auth.refresh_failed` ожидается; alert обработать в incident.

Это даёт окно ~5–15 мин user-disruption (vs стандартный 31 день grace) — приемлемо при compromise.

### Тесты

См. `JwtServiceTest`:
- `token signed by primary verifies with dual-key configuration`
- `token signed by old key still verifies after rotation (secondary fallback)`
- `token signed by completely unknown key fails (no fallback)`
- `new tokens are always signed by primary, never by secondary`
- `identical primary and secondary rejected in prod`
- `expired token does not fall through to secondary`

---

## DATABASE_PASSWORD — Yandex Managed PG

См. infra-plan I18 / I30. Процедура (после Lockbox setup):

1. Yandex Managed PG → User → Reset password. Получить новый пароль.
2. Обновить Lockbox secret `qleex-prod/database`.
3. Rolling restart backend (Hikari pool пересоздаст соединения с новым паролем).
4. Verify: `actuator/health/db` → UP.

Старый пароль автоматически деактивирован Yandex после reset — нет grace window.

---

## TBANK_PASSWORD — T-Bank Acquiring

1. T-Bank Личный кабинет → Терминалы → выбранный терминал → «Сменить пароль».
2. Новый пароль в Lockbox `qleex-prod/tbank`.
3. Rolling restart backend.
4. Smoke: тестовый платёж в sandbox должен пройти.

T-Bank сам не поддерживает dual-password — момент ротации = downtime ~30 сек на роллинг рестарт. Лучше делать в low-traffic окно.

---

## S3 (Yandex Object Storage) — IAM key

1. Yandex Cloud Console → Сервисный аккаунт `qleex-app` → Создать новый ключ. Старый НЕ удалять сразу.
2. Lockbox secret `qleex-prod/s3` → новый key.
3. Deploy → backend подхватывает новый key.
4. Wait 24h → удалить старый key (S3 не имеет TTL для активных запросов; 24h перекрывает любые in-flight uploads).

---

## TELEGRAM bot tokens

⚠️ **Compromised TG bot tokens** — invalidate через `/revoke` в @BotFather немедленно. Rotation:

1. @BotFather → `/token` → выбрать @QleexBot или @QleexProBot → revoke + получить новый.
2. Lockbox secret `qleex-prod/telegram-{client|master}` → новый.
3. Rolling restart backend (poller пересоздаст соединение).

Webhook URLs не нужно менять — токен передаётся в URL path.

---

## Audit checklist (после каждой ротации)

- [ ] `audit_events` содержит запись `SECRET_ROTATED` с актуальной метой
- [ ] Lockbox старый секрет: `state=DEPRECATED, deactivated_at=<ts>`
- [ ] Smoke test пройден (auth, payment, S3 upload, TG message)
- [ ] Метрики ошибок (jwt.signature_failed, db.connection_failed, etc) — не выросли через 24ч
- [ ] CHANGELOG.md → запись о ротации (без значения секрета)
