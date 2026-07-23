# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Infra ops now run from Mac (consolidated 2026-06-03)

All cloud ops (`tofu apply`, `yc`, SSH to the prod VM, Postbox/Cloudflare,
go-live scripts) are done from THIS Mac. The earlier Windows-only constraint
is retired.

One-time Mac setup gaps (verify before the first `tofu apply` / go-live):
- `yc` is installed (`/Users/kirill/yandex-cloud/bin/yc`) but the profile is
  empty → run `yc init` to authenticate.
- No AWS CLI → `brew install awscli` (needed by `provision-postbox.sh`).
- No SSH keypair → `ssh-keygen` + register the pubkey with the VM.

**OpenTofu mirror gotcha.** The `.tf` config, state and `terraform.tfvars` ARE
on this Mac (`infra/terraform/environments/prod/`). Direct registry access is
blocked, so everything goes through the Yandex mirror — but OpenTofu on macOS
reads `~/.tofurc`, NOT the XDG path `~/.config/opentofu/tofurc`. With the config
in the XDG location only, every `tofu init` fails with *"host
registry.terraform.io does not offer a OpenTofu provider registry"*. Keep the
copy at `~/.tofurc` (or export `TF_CLI_CONFIG_FILE`).

Second gotcha: `tofu providers lock` **ignores the mirror in the config file** —
it needs the flag explicitly. The prod lock is checked in with hashes for BOTH
platforms (Mac workstation + linux_amd64 VM/CI); regenerate it the same way, or
a lock made on one platform breaks the other:

```bash
tofu providers lock -net-mirror=https://terraform-mirror.yandexcloud.net/ \
  -platform=darwin_arm64 -platform=linux_amd64
```

Strip any hash-less `registry.opentofu.org/*` blocks that command adds — the
config pins `registry.terraform.io/*` sources on purpose, and an entry without
hashes silently disables checksum verification for that provider.

See the go-live sequence: the launch toolkit is `deploy/scripts/*`
(`bootstrap-vm.sh`, `cert-bootstrap.sh`, `provision-postbox.sh`,
`publish-dns-cloudflare.sh`, `check-email-dns.sh`, `seed-admin.sh`,
`smoke-test.sh`, `install-backup-cold.sh`).

Building images from the Mac without CI → `Dockerfile.runtime` (runtime-only,
host-built artifact). Prerequisites and the reason it exists:
`docs/runbooks/manual-deploy-runtime-image.md`.

## Email templating — shared package (added 2026-05-18, ADR 0012 Phase 5)

Brand tokens + react-email components + Thymeleaf bridge live in the
**private** repo `qleex-git/email-components`, consumed via SHA-pinned
`git+https://` dependency in this repo's `package.json`. Shared component
sources are NOT vendored in-repo — only top-level template `.tsx` files live
under `src/main/resources/email-src/` (plus a small `_local/` helper dir).
Since the Phase-4 MJML retire (ADR 0012, 2026-06) react-email is the **only**
engine: `.tsx` → `templates/email/<name>.html` via `./gradlew
compileEmailTemplates`; there is no `email-src-rx/` / `templates/email-rx/`
parallel tree anymore. Imports look like:

```tsx
import { Button, Layout, LegalFooter } from '@qleex/email-components';
import { I18n, Var, TH, Show, Raw } from '@qleex/email-components/bridge';
import { colors, layout } from '@qleex/email-components/tokens';
```

**To change a brand colour or component**: edit the shared repo, bump the
SHA-pin in BOTH `qleex-git/Qleex` and `qleex-git/qleex-web` together. See
`docs/runbooks/email-components-upgrade.md` for the coordinated procedure.

**CI auth**: requires `EMAIL_COMPONENTS_TOKEN` secret (fine-grained PAT,
Contents:read on `qleex-git/email-components`). Composite action at
`.github/actions/setup-email-components-auth/` wires it into npm. Setup
instructions in the runbook above.

## Commands

```bash
# PostgreSQL обязателен ДО старта приложения — иначе Flyway валится на старте
docker-compose up -d
./gradlew bootRun --args='--spring.profiles.active=local'
```

Остальное — стандартные gradle-таски. Версии стека смотри в `build.gradle.kts`
и `gradle/libs.versions.toml`; из неочевидного: Kotlin JVM target явно запинен
`JVM_23` (JDK 25 не поддерживается Kotlin 2.1.10), PostgreSQL слушает **5433**,
не 5432.

## Архитектура

**Qleex** — Kotlin + Spring Boot 4 backend для платформы мгновенной записи к бьюти-мастерам. API-first: один backend обслуживает Telegram Mini App (MVP), Web, Android, iOS, Admin и Support.

Модули лежат в `src/main/kotlin/com/qleex/<модуль>/` по структуре
`entity/`, `repository/`, `dto/`, `enums/` + сервис и контроллер в корне пакета —
состав смотри через `ls`. Из неочевидного: `common/response/ApiResponse<T>` —
единая обёртка ВСЕХ ответов, `common/exception` маппит `NotFoundException` в 404
и `BusinessRuleException` в 409.

### Auth-флоу

**Phone OTP:**
1. `POST /api/v1/auth/phone/request` — `{ phone }` → генерирует 6-значный OTP, отправляет через `SmsSender`
2. `POST /api/v1/auth/phone/verify` — `{ phone, code, deviceId? }` → верифицирует OTP → при первом входе автосоздаётся `CLIENT` → возвращаются токены

**Email OTP:**
1. `POST /api/v1/auth/email/request` — `{ email }` → генерирует 6-значный OTP, отправляет через `EmailSender`
2. `POST /api/v1/auth/email/verify` — `{ email, code, deviceId? }` → верифицирует OTP → токены

**Telegram Mini App:**
1. `POST /api/v1/auth/telegram` — `{ initData }` из `Telegram.WebApp.initData`, проверяет HMAC-SHA256 подпись с bot token → выдаёт токены

**Telegram Deep-Link:**
1. `POST /api/v1/auth/telegram/intent` — создаёт сессию, возвращает `{ sessionToken, deepLink, expiresInSeconds }`. Пользователь переходит по `deepLink` → бот отправляет OTP-код в чат
2. `POST /api/v1/auth/telegram/verify` — `{ sessionToken, code, deviceId? }` → верифицирует OTP → токены

**Google/Apple OAuth (OFF по умолчанию):**
1. `POST /api/v1/auth/google` — `{ idToken, deviceId? }` → проверяет Google ID token через JWKS → токены
2. `POST /api/v1/auth/apple` — `{ idToken, deviceId? }` → проверяет Apple ID token через JWKS → токены
- Включается через `app.auth.oauth.google.enabled: true` / `app.auth.oauth.apple.enabled: true`
- При disabled → 403 `OAuthProviderDisabledException`

**Общее:**
- ⚠️ У Telegram-логина **нет бэкенд-выключателя** — `/api/v1/auth/telegram*` отгружается
  всегда. Единственный гейт — сборочный флаг фронта `NEXT_PUBLIC_TELEGRAM_AUTH_ENABLED`
  (dark на проде, продуктовое решение). Он шире авторизации: тем же флагом скрыты CTA
  «Открыть Telegram-бот» на главной и строка Telegram в подключённых аккаунтах
- `POST /api/v1/auth/refresh` — ротация refresh-токена
- Все auth-флоу используют общий `AuthService.findOrCreateUser(provider, providerUserId)` — ищет `UserAuthIdentity`, при отсутствии создаёт `User(CLIENT)` + identity
- Все auth-флоу логируют через `AuditService` (OTP_REQUESTED, OTP_VERIFIED, OTP_VERIFY_FAILED, TELEGRAM_LOGIN_*, OAUTH_LOGIN, OAUTH_PROVIDER_DISABLED)

**OTP-сервис (`OtpCodeService`):**
- Коды 6-значные, хранятся как SHA-256 хэш в таблице `otp_codes`
- TTL: 5 мин, макс. попыток: 5, rate limit: 3 запроса за 10 мин на identifier+type
- Единый для PHONE, EMAIL, TELEGRAM_LOGIN (enum `OtpType`)
- Конфигурация: `app.auth.otp.*` в `application.yml`

Access token: JWT с `role` claim, живёт 15 мин. Refresh token: случайный UUID, хранится в БД как SHA-256 хэш, живёт 30 дней.

### API зоны (RBAC)

| Префикс | Доступ |
|---|---|
| `/api/v1/auth/**` | Публичный (без токена) |
| `/api/v1/public/**` | Публичный (профили мастеров, слоты) |
| `/api/v1/app/**` | Любой аутентифицированный (CLIENT, MASTER) |
| `/api/v1/support/**` | SUPPORT, ADMIN |
| `/api/v1/admin/**` | ADMIN |

Роли: `CLIENT`, `MASTER`, `ADMIN`, `SUPPORT`. Провайдеры: `PHONE`, `EMAIL`, `TELEGRAM`, `GOOGLE`, `APPLE`.

Список эндпоинтов — в контроллерах (`MasterController`, `BookingController`)
и в Swagger UI на `/swagger-ui.html`; здесь не дублируется, чтобы не разъезжался.
Неочевидные ограничения: услуги удаляются мягко (soft delete), расписание
заменяется целиком одним PUT, портфолио — максимум 20 фото.

Статусы брони: `PENDING → CONFIRMED → COMPLETED / NO_SHOW`, `PENDING/CONFIRMED → CANCELLED`.

### Алгоритм свободных слотов

Для `GET /public/masters/{id}/slots?date=&serviceId=`:
1. Загрузить расписание мастера для дня недели
2. Загрузить не-`CANCELLED` бронирования за этот день
3. Итерировать блоки расписания шагами `durationMinutes` — кандидат свободен если не пересекается ни с одной бронью
4. Вернуть `List<SlotDto(startsAt, endsAt)>`

### Промокоды, скидки и реферальная программа

**Главный неочевидный факт: скидка сегодня физически не может примениться на проде.**
Промокод отвергается, если `paymentMode != FULL_CARD` — это проверяется в четырёх
независимых точках (`PromoCodeService` — валидация, `applyToBooking`, `validateOrThrow`,
`getBestForUser`; плюс `BookingService` перед вызовом). А `PAYMENTS_ENABLED=false`, то
есть режим всегда `DEPOSIT_PLUS_CASH`. Это сделано намеренно — не «чинить».

**Экономика скидки** (`PaymentFeeCalculator`): мастер всегда получает выплату с ПОЛНОЙ
недисконтированной цены, скидку абсорбирует платформа, `platformFeeKopecks` уходит в
минус. Ни один код не предполагает, что комиссия ≥ 0.

⚠️ **Ловушка при попытке разрешить скидки офлайн.** Доход мастера в офлайн-режиме
считается `MasterIncomeQueries` как `snapshot − discount`. Если просто снять гейт
FULL_CARD, платформенная акция **молча спишется с дохода мастера** — прямо против
конвенции `PaymentFeeCalculator`. Леджера обязательств в проекте НЕТ
(`FinanceJournalService` — read-only агрегатор, `ExpenseEntry` в коде помечен «это не
леджер»), записать долг платформы перед мастером некуда. Прежде чем включать скидки
офлайн, нужно решить, кто их финансирует, и завести источник скидки — сейчас
`discount_amount_kopecks` это голый скаляр, «скидка мастера» и «скидка платформы»
неразличимы.

**Реферальная программа** (`com.qleex.referral`, миграция `V79`, флаг
`app.referral.enabled`). Граф «кто кого привёл» лежит в отдельной таблице `referrals`
(`ATTRIBUTED → QUALIFIED → REWARDED`, плюс `REJECTED`), а сами скидки НЕ дублируются —
приглашение и награда это обычные строки в `promo_codes` с типами `REFERRAL_FRIEND` /
`REFERRAL_REWARD` и `owner_user_id` = реферер. Следствие из абзацев выше: награда
начисляется и **ждёт** включения платежей. Интерфейс обязан говорить это прямо
(«активируется вместе с оплатой картой») и не обещать «−X%», который сегодня не сработает.

Атрибуция сделана отдельным `POST /api/v1/app/referrals/claim`, а не прокидыванием
`referralCode` во все пять флоу регистрации. Награда выпускается хендлером доменного
события `BOOKING_COMPLETED` (прецедент — `InventoryDeductionHandler`), не шедулером.

### Telegram Bot

- **Long polling** — daemon thread стартует через `ApplicationRunner` при запуске приложения
- **`/start`** — автоматически привязывает `telegram_chat_id` к пользователю если он входил через Telegram; для phone-auth пользователей — через deeplink-токен `/start link_<token>`; для deep-link auth — `/start login_<sessionToken>` (отправляет OTP-код в чат)
- **Уведомления** (`NotificationService`):
  - Мастеру: новая запись
  - Клиенту: запись подтверждена / отменена мастером
  - Мастеру: запись отменена клиентом
  - Обоим: напоминание за 24ч и за 1ч до записи
- **Reminders** (`ReminderScheduler`, `@Scheduled`): каждые 5 мин (24ч окно) и каждую минуту (1ч окно); идемпотентно через `reminder_24h_sent_at` / `reminder_1h_sent_at`
- Если `TELEGRAM_BOT_TOKEN` не задан — polling отключается автоматически

### База данных

Миграции Flyway в `src/main/resources/db/migration/`, формат `V{n}__{описание}.sql`.

**🔻 RE-SQUASH 2026-07-24 — ПРИМЕНЁН (актуальный).** Бывший `V1__baseline` +
дельты V2..V92 (91 файл) схлопнуты в один свежий `V1__baseline.sql` (pg_dump-снимок
схемы + seed после всей цепочки на PG18+PostGIS3.6). Прод ещё не bootstrap-нут
(Offline Settlement Mode) → применяется чисто. Любую dev/CI БД со старой историей —
**wipe** (drop+recreate; `flyway repair` не поможет, другой V1-checksum).
Верификация 2026-07-24 (apples-to-apples): все 91 миграции применяются по порядку;
parity-diff baseline↔цепочка = 6 строк, все косметика `= ANY(ARRAY[...])`; **реальный
Flyway-движок** (`flyway/flyway:11`) применил файл начисто → `flyway_schema_history`
v1; объекты идентичны. `./gradlew test` в этот заход НЕ гонялся (на машине было
~320МБ свободных, сьюту нужно 2ГБ+Testcontainers) — прогнать перед прод-wipe (Фаза
C.1). Подробно — `docs/runbooks/migration-squash.md` (верхняя секция).

(Предыдущий сквош 2026-06-08 схлопнул первые V1–V82; та секция рунбука сохранена как
история.)

⚠️ **Нумерация после сквоша рестартовала с `V2`.** После re-squash 2026-07-24 на диске
снова только `V1__baseline.sql`; следующая миграция = **V2**. «Новые миграции — с V2+»
означает рестарт нумерации на каждом сквоше, а не то, что номер вечно равен 2. **Номер
следующей миграции всегда бери из файловой системы, а не из этого абзаца:**

```bash
ls src/main/resources/db/migration | sort -V | tail -1
```

(Ошибка реальная, не гипотетическая: 2026-07-21 буквальное чтение «с V2+» едва не
породило `V2__…` поверх существующей `V2__db_review_followups.sql` — коллизия имени и
checksum-конфликт Flyway.) Подробно: `docs/runbooks/migration-squash.md`.

`V1__baseline.sql` (re-squash 2026-07-24) содержит: 4 расширения (`btree_gist`,
`pg_trgm`, `pgcrypto`, `postgis`), **118 таблиц, ~520 индексов, 5 `EXCLUDE USING gist`**
(анти-двойная-запись; 5-е — личный календарь салон-владельца, V86), audit hash-chain
(функции + 3 триггера), все enum-as-TEXT CHECK, FK-индексы, 56 seed-строк
(audit-anchors 4, Moscow landmarks 43, legal_documents 9). Только `CREATE INDEX` без
`CONCURRENTLY` → Flyway гоняет baseline в одной транзакции.

В baseline вложены фиксы из DB-ревью + хардеринга 2026-06-08 (каждый delta
verified apples-to-apples diff'ом): +3 native-geography GIST-индекса для
`ST_DWithin` radius (рядом с сохранёнными geometry-cast для `ST_Intersects` bbox);
−2 избыточных prefix-индекса; +индекс/FK на `notification_email_engagement.user_id`;
`booking_number_seq CACHE 50`; **+10 индексов на все неиндексированные FK**;
**`search_path` запинён на всех 4 функциях**; **+2 CHECK** на единственные
enum-as-TEXT без него (`registration_pending_tokens.provider`,
`users.deletion_previous_status`); **−20 избыточных индексов** (каждый — строгий
префикс покрывающего). Аудит чист: у каждой таблицы PK, нет SECURITY DEFINER,
нет дубль-индексов, у каждого enum-as-TEXT есть CHECK, каждый FK индексирован,
деньги BIGINT, время TIMESTAMPTZ. Подробно — `docs/runbooks/migration-squash.md`.

⚠️ **Исторические вехи ниже — это СТАРАЯ, до-сквошная нумерация.** Тех файлов больше
нет (схлопнуты в baseline), и их номера **пересекаются с сегодняшними**: например
до-сквошная V25 — это audit hash-chain, а нынешняя `V25__master_moderation.sql` — совсем
другое. Не ищи эти номера в `db/migration/` и не соотноси их с текущими файлами; список
дан только для понимания, откуда взялась схема:
V19–V21 деньги → `BIGINT`; **V24 удалила `subscriptions`** (premium-tier вырезан
2026-04-27); V25–V32 audit hash-chain + outbox; V39/V40/V65/V66 legal-acceptances +
click-/browse-wrap; V51–V56 email-кампании (§11.5); V71/V72 quiet-hours;
V77–V81 staff-auth governance; V82 `telegram_phone_verified_at`.

При изменении схемы — **только новая** миграция со следующим свободным номером
(см. команду выше), baseline иммутабелен.

⚠️ После re-squash 2026-07-24 весь диапазon V2..V92 **свёрнут в baseline** — этих
файлов на диске больше НЕТ (депозит-по-риску, city-waitlist, master-moderation-paused,
referrals, cyclic schedules, salon resources, client blocks, master credentials,
slot-step/slot-type и т.д. — всё внутри `V1__baseline.sql`). Не ищи их в
`db/migration/`. Единственный файл там — `V1__baseline.sql`.

Enum-ы хранятся как `TEXT` с `CHECK`-ограничениями — совместимо с `@Enumerated(EnumType.STRING)`.

Двойная запись предотвращается на уровне БД: `EXCLUDE USING GIST (master_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&) WHERE status != 'CANCELLED'`.

Для локальной разработки — Docker Compose поднимает PostgreSQL 18 на порту **5433**, credentials: `qleex/qleex/qleex`.

### Переменные окружения

| Переменная | Описание |
|---|---|
| `DATABASE_URL` | JDBC URL (дефолт: `jdbc:postgresql://localhost:5433/qleex`) |
| `DATABASE_USERNAME` | Пользователь БД |
| `DATABASE_PASSWORD` | Пароль БД |
| `JWT_SECRET` | Секрет для подписи JWT (мин. 32 символа) |
| `TELEGRAM_BOT_TOKEN` | Токен бота (валидация initData + отправка уведомлений) |
| `TELEGRAM_BOT_USERNAME` | Username бота без @ (дефолт: `QleexBot`) — для deep-link URL |
| `GOOGLE_CLIENT_ID` | Google OAuth client ID (требуется если `app.auth.oauth.google.enabled: true`) |
| `APPLE_CLIENT_ID` | Apple OAuth client ID (требуется если `app.auth.oauth.apple.enabled: true`) |
| `PHONE_AUTH_ENABLED` | Master gate для phone-OTP. Default `false` — `/api/v1/auth/phone/*` возвращают 404, `SmsSenderStartupValidator` отключён. Включается после ИП и контракта с SMS-агрегатором; frontend mirrors через `NEXT_PUBLIC_PHONE_AUTH_ENABLED`. См. `docs/runbooks/phone-auth-toggle.md` |
| `PAYMENTS_ENABLED` | Default `false` = **Offline Settlement Mode** (текущая прод-поза). Клиент платит мастеру наличными на месте; строки `payments` НЕ создаются вообще, комиссия платформы фактически 0 ₽. Это `@ConditionalOnProperty` на этапе старта → переключение требует передеплоя, не рестарта флага |
| `REFERRAL_ENABLED` | `app.referral.enabled`, default `false`. Гейт реферальной программы (`com.qleex.referral`); frontend mirrors через `NEXT_PUBLIC_REFERRAL_ENABLED` |

### OpenAPI / Swagger

- Зависимость: `springdoc-openapi-starter-webmvc-ui:3.0.1` (версия для Spring Boot 4)
- Swagger UI: `http://localhost:8080/swagger-ui.html`
- JSON-схема: `http://localhost:8080/v3/api-docs`
- CORS разрешён для: `localhost:3000`, `qleex.com`, `master.qleex.com`, `admin.qleex.com`

### Директива точности

Если промпт пользователя заканчивается на "make no mistakes" (в любом регистре) — перед ответом перепроверь всю логику, факты, код и вычисления. Предпочитай точность скорости. Если в чём-то не уверен — скажи явно.

### Ключевые соглашения

- Все контроллеры возвращают `ResponseEntity<ApiResponse<T>>`
- `@AuthenticationPrincipal User user` — получение текущего пользователя в защищённых endpoint-ах
- `@PreAuthorize("hasRole('MASTER')")` — для MASTER-only эндпоинтов
- Новые модули следуют структуре: `entity/`, `repository/`, `dto/`, `enums/`, сервис и контроллер в корне пакета
- Boolean поля вида `isActive` сериализуются Jackson как `active` (стандартное поведение геттеров)
- Jackson 3.x (`tools.jackson`) — `WRITE_DATES_AS_TIMESTAMPS` удалён; даты сериализуются в ISO-8601 строки по умолчанию
- Kotlin JVM target явно задан `JVM_23` в `build.gradle.kts` (JDK 25 не поддерживается Kotlin 2.1.10)

### DTO / API — соглашения по именованию

- **Цены**: в БД хранятся в копейках (`price_kopecks INT`), в API отдаются в рублях (`price: Int`). Конвертация в DTO-слое: `price = priceKopecks / 100`, при записи: `priceKopecks = dto.price * 100`. Entity-поля не переименовываются.
- **Услуги**: в Entity поле называется `name`, в `MasterServiceDto` и `CreateMasterServiceDto` — `title`.
- **Сводка мастера**: `MasterProfileSummaryDto` содержит `services: List<MasterServiceDto>` и `bio: String?` (вместо `serviceCount`).
- **Расписание**: в `MasterProfileDto` поле `schedule: List<MasterScheduleDto>` (не `schedules`).
- **Фронтенд**: `qleex-web` — отдельный репозиторий Next.js, ожидает поля `title`, `price`, `schedule`, `active`.
