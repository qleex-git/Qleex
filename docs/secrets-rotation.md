# Secrets Rotation Playbook

> **Status:** Lockbox live as of 2026-04-29 (W6.3 + W6.6). All
> procedures below assume the staging stack exists; prod follows the
> same shape once `environments/prod/` is composed.

## Принципы

1. **Никогда** не делать "стоп-rotate-старт" — все секреты ротируются
   с overlap window, чтобы активные сессии не инвалидировались.
2. Ротация — **без даунтайма**. Если секрет нельзя ротировать без
   даунтайма — это архитектурный bug, не оперативный.
3. Каждая ротация логируется в `audit_events` с действием
   `SECRET_ROTATED` и meta `{kind, rotated_by, ts}`.
4. Старый секрет **должен быть** деактивирован после grace window —
   иначе compromise stays.

## Где какой секрет живёт

| Секрет                          | Where                                                | How rotated                       | Grace window  |
|---------------------------------|------------------------------------------------------|-----------------------------------|---------------|
| `JWT_SECRET`                    | Lockbox `qleex-${env}-app-env`                       | terraform taint + dual-key deploy | 31 дней       |
| `OTP_PEPPER`                    | Lockbox `qleex-${env}-app-env`                       | terraform taint + restart         | минуты (OTP TTL = 5 мин) |
| `DATABASE_PASSWORD`             | Lockbox `qleex-${env}-app-env`                       | terraform taint + rolling restart | none (atomic)  |
| `REDIS_PASSWORD`                | Lockbox `qleex-${env}-app-env`                       | terraform taint + rolling restart | none (atomic)  |
| `S3_{ACCESS,SECRET}_KEY` (media)| Lockbox `qleex-${env}-app-env`                       | terraform taint + 24h overlap     | 24 часа       |
| `TELEGRAM_*_BOT_TOKEN`          | `terraform.tfvars` → Lockbox via `external_secrets`  | @BotFather + tfvars + apply       | none (atomic)  |
| `TBANK_PASSWORD`                | `terraform.tfvars` → Lockbox via `external_secrets`  | T-Bank LK + tfvars + apply        | none (~30s)    |
| `SMTP_PASSWORD`                 | `terraform.tfvars` → Lockbox via `external_secrets`  | Yandex 360 + tfvars + apply       | none           |
| Deployer SA static-access-keys  | Lockbox `qleex-bootstrap-deployer`                   | bootstrap taint + import-state    | minutes        |
| Deployer SA JSON key (CI)       | GitHub Secret `YC_SA_JSON_KEY`                       | `yc iam key create` + GH update   | overlap on yc |
| Lockbox KMS keys                | Yandex KMS (per-env)                                 | auto-rotates 365d (configured)    | KMS-managed   |

`tfvars` is gitignored; secrets that originate outside Yandex (bot
tokens, T-Bank, SMTP) reach Lockbox by passing through `terraform.tfvars`
in CI's working tree — never committed.

---

## JWT_SECRET — dual-key rotation

### Архитектура

`JwtService` поддерживает **primary** (`app.jwt.secret` / env
`JWT_SECRET`) и опциональный **secondary** (`app.jwt.secondary-secret` /
`JWT_SECONDARY_SECRET`):

- **Issue** (`generateAccessToken`): всегда подписывается primary.
- **Verify** (`extractClaims`): пробуется primary → при
  `SignatureException` И secondary не пуст → пробуется secondary.
- **Expired/malformed токены** не fallback на secondary — secondary
  расширяет только signing key set, не TTL.

### Grace window

| Артефакт         | TTL                              | Минимальный grace |
|------------------|----------------------------------|-------------------|
| Access token     | 15 мин (clients) / 5 мин (staff) | 30 мин            |
| Refresh token    | 30 дней                          | 30 дней           |

**Минимальный grace для полной ротации = 30 дней + 1 день буфер = 31 день.**

### Процедура (через Terraform + Lockbox)

#### Phase 0 — Prepare new key

```bash
NEW_JWT=$(openssl rand -base64 48)
```

Записать в локальный keepass / 1Password — потеря этого значения до
завершения Phase 3 безвозвратна.

#### Phase 1 — Add secondary (deploy primary=new, secondary=old)

В `infra/terraform/environments/${env}/secrets.tf` секция `external_secrets`
получает вручную добавленные ключи `JWT_SECRET` (новый) и
`JWT_SECONDARY_SECRET` (старый — текущий primary, копируется из старого
Lockbox версии):

```hcl
# Temporary override during rotation. Removed in Phase 3.
external_secrets = merge(var.external_secrets, {
  JWT_SECRET           = "<NEW_JWT>"
  JWT_SECONDARY_SECRET = "<OLD_JWT>"  # was the primary; for verify-fallback
})
```

`tofu apply` → новая Lockbox версия → SSH на VM → `fetch-secrets.sh
--env ${env}` → `docker compose up -d --no-deps backend` (rolling).

Smoke: текущая login session должна продолжать работать; новый login
выдаёт токен подписанный новым ключом. Логи:
`JWT dual-key rotation enabled (verify falls back to secondary key)`.

#### Phase 2 — Wait grace window (≥30 days)

Мониторить `jwt.secondary_verifications_total` — должен падать к нулю.
Алерт настроен на отсутствие падения через 25 дней (см. infra-plan W5).

#### Phase 3 — Remove secondary

Откатить override в `secrets.tf` обратно на стандартный (`JWT_SECRET`
авто-генерится `random_password.jwt_secret`). `tofu apply` пересоздаст
Lockbox версию без `JWT_SECONDARY_SECRET`. Rolling restart.

Verify: лог `JWT dual-key rotation enabled` **не появляется** на старте.

### Emergency rotation (compromise)

Skip the 30-day wait:

1. Phase 1 deploy с new primary + compromised → secondary.
2. Через **5 минут** (= staff AT TTL) — Phase 3 deploy: secondary
   удалён. Все active sessions с compromised key invalidated.
   Пользователи переавторизуются.

Окно ~5–15 мин user-disruption приемлемо при compromise.

### Тесты

См. `JwtServiceTest`: dual-key verify, primary-only signing, expired
token не падает на secondary, identical primary/secondary отклоняется
в prod.

---

## OTP_PEPPER — таинт + рестарт

`OTP_PEPPER` хеширует OTP-коды в БД (V8 миграция). При компрометации
peppера весь pre-rotation OTP-код пул становится бесполезен на стороне
сервера, но это OK — все active OTP коды истекают за 5 минут (`app.auth.otp.ttl`).

```bash
cd infra/terraform/environments/${env}
tofu taint random_password.otp_pepper
tofu apply
ssh ubuntu@$(tofu output -raw vm_external_ip)
sudo /opt/qleex/deploy/scripts/fetch-secrets.sh --env ${env}
sudo docker compose -f /opt/qleex/docker-compose.prod.yml up -d --no-deps --force-recreate backend
```

Side-effect: все unverified OTP коды от предыдущего pepperа перестают
проходить verify — клиенты повторно запросят `phone/request`. Acceptable.

---

## DATABASE_PASSWORD — Yandex Managed PG

Yandex MDB не поддерживает dual-password, поэтому атомарная ротация
через Terraform-managed user.

```bash
cd infra/terraform/environments/${env}
tofu taint module.pg.random_password.user
tofu apply               # обновит user пароль И Lockbox версию атомарно
ssh ubuntu@$(tofu output -raw vm_external_ip)
sudo /opt/qleex/deploy/scripts/fetch-secrets.sh --env ${env}
sudo docker compose -f /opt/qleex/docker-compose.prod.yml restart backend
```

Hikari pool пересоздаст соединения с новым паролем. Verify:
`actuator/health/db` → UP. ~5-10 секунд "сквозного" downtime пока
пересоздаются connections — это в рамках допустимого для ротации.

---

## REDIS_PASSWORD — Managed Redis

Тот же подход, что и DB:

```bash
tofu taint module.redis.random_password.auth
tofu apply
# fetch + restart backend
```

Redis cache flushed на уровне клиента (Spring data Redis пересоздаёт
connection); rate-limit token buckets теряются если
`persistence_mode=OFF` (staging) — в prod `persistence_mode=ON`,
buckets выживают.

---

## S3 (Yandex Object Storage) media bucket — IAM key

```bash
# 1. Создать второй ключ для media SA вручную (SDK генерация старого
#    + нового одновременно для overlap):
yc iam access-key create --service-account-name qleex-${env}-media-sa
# Сохранить access-key + secret-key из output.

# 2. Подложить новый ключ в Lockbox через external_secrets override:
#    external_secrets = merge(..., { S3_ACCESS_KEY = "<new>", S3_SECRET_KEY = "<new>" })
tofu apply
# fetch + restart backend.

# 3. Wait 24h — все in-flight uploads/downloads используют новый ключ.

# 4. Удалить старый ключ:
yc iam access-key list --service-account-name qleex-${env}-media-sa
yc iam access-key delete <OLD_ACCESS_KEY_ID>

# 5. Откатить override — let module.media_bucket снова be source-of-truth.
#    На следующем apply Lockbox version обновится с авто-генерёнными ключами.
```

Терраформ-managed media SA static-access-key не имеет нативного
"create-second-key" — поэтому overlap делается через manual `yc iam
access-key create` вне state, потом state становится канонiчным после
финального apply.

---

## TELEGRAM bot tokens

⚠️ **Compromised TG bot tokens** — `/revoke` в @BotFather немедленно.

```bash
# 1. @BotFather → /token → @QleexBot (или @QleexProBot) → revoke.
#    Скопировать новый токен.

# 2. Обновить tfvars:
${EDITOR:-vim} infra/terraform/environments/${env}/terraform.tfvars
#   external_secrets = {
#     TELEGRAM_CLIENT_BOT_TOKEN = "<новый>"
#     ...
#   }

tofu apply
# fetch + restart backend (poller пересоздаст соединение).
```

Webhook URLs не меняются — токен передаётся в URL path.

---

## TBANK_PASSWORD — T-Bank Acquiring

T-Bank не поддерживает dual-password.

```bash
# 1. T-Bank ЛК → Терминалы → выбранный → "Сменить пароль". Сохранить.

# 2. Update tfvars + apply + fetch + restart.
```

Окно downtime ~30 сек на роллинг рестарт; делать в low-traffic.

---

## SMTP_PASSWORD — Yandex 360 / app password

```bash
# 1. Yandex 360 admin → пользователь noreply@qleex.com → сгенерировать
#    новый app password.
# 2. Update tfvars + apply + fetch + restart.
```

Email отправка восстанавливается на следующем `MailService` invocation
(no warm-up).

---

## Deployer SA static-access-keys (S3 backend creds)

Эти ключи защищают всё остальное. Их компрометация = attacker может
прочитать tfstate (содержит все DB passwords + S3 keys + bot tokens).

```bash
cd infra/terraform/bootstrap

# 1. Sanity: убедиться что local state не залип после migrate:
ls *.tfstate 2>/dev/null && echo "WARN: local state present" || echo "OK"

# 2. Pull current state, taint static key:
tofu taint yandex_iam_service_account_static_access_key.deployer
tofu apply               # генерит новый key, обновляет Lockbox
# tofu apply УПАДЁТ под текущими keys: backend reads/writes
# state with old creds. Workaround:

# 2a. Pre-apply: switch to local state temporarily:
#     tofu init -migrate-state -reconfigure (commenting out backend block)
# 2b. Apply locally.
# 2c. Re-enable backend block, init -migrate-state with new keys.

# 3. Re-export new creds for the current shell:
eval "$(yc lockbox payload get --name qleex-bootstrap-deployer --format json | \
  jq -r '.entries[] | "export \(.key)=\(.text_value)"')"

# 4. Update GitHub Actions:
#    The S3 creds live in Lockbox; CI re-fetches them on every run.
#    Nothing to update in GitHub.
```

The chicken-and-egg here is unavoidable; do this maintenance during
a planned window.

---

## Deployer SA JSON key (CI auth)

Stored ONLY as the GitHub Secret `YC_SA_JSON_KEY`. CI uses this to
authenticate yc CLI + the yandex provider; from there it pulls
everything else from Lockbox.

```bash
# 1. Create a new key (yc allows multiple authorized keys per SA):
yc iam key create \
  --service-account-name qleex-deployer \
  --output qleex-deployer-new.json

# 2. Update GitHub Secret. Old key remains valid until step 4 — overlap
#    so an in-flight CI run doesn't break.
gh secret set YC_SA_JSON_KEY < qleex-deployer-new.json

# 3. Trigger a no-op workflow to verify the new key works (e.g., a PR
#    touching infra/terraform/README.md to fire terraform-plan.yml).

# 4. Once green, delete the old key:
yc iam key list --service-account-name qleex-deployer
yc iam key delete <OLD_KEY_ID>

# 5. Shred the local file:
shred -u qleex-deployer-new.json
```

---

## Lockbox KMS keys

Yandex KMS keys backing Lockbox are configured with
`rotation_period = "8760h"` (365d) in the lockbox module. Yandex
auto-rotates the key version internally — existing Lockbox versions
re-encrypt transparently. **No operator action required**.

To force-rotate before the 365d mark (e.g. after an audit finding):

```bash
yc kms symmetric-key list --folder-id $YC_FOLDER_ID
yc kms symmetric-key rotate --id <key-id>
```

Lockbox secrets transparently use the new active version. Old versions
stay re-decryptable until you delete them via `yc kms symmetric-key
version delete`.

---

## Audit checklist (после каждой ротации)

- [ ] `audit_events` содержит запись `SECRET_ROTATED` с актуальной метой.
- [ ] Новая Lockbox version: `yc lockbox payload list --name qleex-${env}-app-env`
      показывает свежий version_id с актуальным `created_at`.
- [ ] `fetch-secrets.sh --env ${env} --diff` показывает только expected
      key-set (or no diff if backend already pulled).
- [ ] Smoke test пройден (auth, payment, S3 upload, TG message).
- [ ] Метрики ошибок (`jwt.signature_failed`, `db.connection_failed`,
      `redis.command_failed`, `s3.upload_failed`, `telegram.send_failed`)
      не выросли через 24ч.
- [ ] CHANGELOG.md → запись о ротации (без значения секрета, только
      `kind` + `ts`).
- [ ] Если ротация была emergency: postmortem в `docs/runbooks/` +
      пройтись по audit-trail чтобы понять blast radius.

## Quick reference — комбо-ротация всех app-env auto-generated

```bash
cd infra/terraform/environments/${env}
tofu taint random_password.jwt_secret \
           random_password.otp_pepper \
           module.pg.random_password.user \
           module.redis.random_password.auth
tofu apply
# fetch + rolling restart
```

Use this annually as a hygiene baseline даже без incident.
