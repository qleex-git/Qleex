# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Infra ops now run from Mac (consolidated 2026-06-03)

All cloud ops (`tofu apply`, `yc`, SSH to the prod VM, Postbox/Cloudflare,
go-live scripts) are done from THIS Mac. The earlier Windows-only constraint
is retired.

One-time Mac setup gaps (verify before the first `tofu apply` / go-live):
- `yc` is installed (`/Users/kirill/yandex-cloud/bin/yc`) but the profile is
  empty → run `yc init` to authenticate.
- `tofu` v1.12.0 + `~/.config/opentofu/tofurc` (Yandex mirror) are ready, but
  the tofu config (`.tf`), S3 backend creds, and `prod.tfvars` are NOT yet on
  this Mac — bring them over before `tofu apply`.
- No AWS CLI → `brew install awscli` (needed by `provision-postbox.sh`).
- No SSH keypair → `ssh-keygen` + register the pubkey with the VM.

See the go-live sequence: the launch toolkit is `deploy/scripts/*`
(`bootstrap-vm.sh`, `cert-bootstrap.sh`, `provision-postbox.sh`,
`publish-dns-cloudflare.sh`, `check-email-dns.sh`, `seed-admin.sh`,
`smoke-test.sh`, `install-backup-cold.sh`).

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
# Запустить PostgreSQL (обязательно перед стартом приложения)
docker-compose up -d

# Запустить приложение с локальным профилем
./gradlew bootRun --args='--spring.profiles.active=local'

# Собрать
./gradlew build

# Запустить все тесты
./gradlew test

# Запустить один тестовый класс
./gradlew test --tests "com.qleex.auth.AuthServiceTest"
```

## Стек

| Компонент | Версия |
|---|---|
| Kotlin | 2.1.10, JVM target 23 (JDK 25) |
| Spring Boot | 4.0.3 |
| Spring Framework | 7.0.5 |
| Gradle | 9.3.1 |
| PostgreSQL | 18 (порт 5433 в Docker) |
| Flyway | 11.x (через Boot BOM) |
| Jackson | 3.x (tools.jackson, через Boot BOM) |
| jjwt | 0.12.6 |
| nimbus-jose-jwt | 10.0.1 |

## Архитектура

**Qleex** — Kotlin + Spring Boot 4 backend для платформы мгновенной записи к бьюти-мастерам. API-first: один backend обслуживает Telegram Mini App (MVP), Web, Android, iOS, Admin и Support.

### Структура пакетов (`com.qleexx`)

| Пакет | Содержимое |
|---|---|
| `common/response` | `ApiResponse<T>` — единая обёртка всех ответов `{ success, data?, message?, error? }` |
| `common/exception` | `GlobalExceptionHandler`, `NotFoundException` (404), `BusinessRuleException` (409) |
| `security/` | `JwtService`, `JwtAuthFilter`, `SecurityConfig` — stateless JWT-пайплайн |
| `auth/` | `AuthController`, `AuthService`, `TelegramAuthService` — основной auth-модуль |
| `auth/otp/` | `OtpCodeService`, `OtpCode`, `OtpCodeRepository`, `OtpType` — единый OTP-сервис (SHA-256 hash, rate limit) |
| `auth/sender/` | `SmsSender`/`EmailSender` интерфейсы + `MockSmsSender`/`MockEmailSender` реализации |
| `auth/telegram/` | `TelegramLoginService`, `TelegramLoginSession`, `TelegramLoginSessionRepository`, `TelegramLoginStatus` — deep-link auth |
| `auth/oauth/` | `GoogleOAuthService`, `AppleOAuthService`, `OAuthProperties`, `OAuthProviderDisabledException` — OAuth (OFF по умолчанию) |
| `users/` | `User`, `UserAuthIdentity`, `RefreshToken`, `TelegramLinkToken`, enum-ы, репозитории, `WhoamiController` |
| `masters/` | Профили мастеров, услуги, расписание, портфолио: `MasterProfileService`, `MasterController` |
| `bookings/` | Бронирования, статусы, слоты: `BookingService`, `BookingController` |
| `bot/` | Telegram Bot: `TelegramBotClient`, `NotificationService`, `TelegramUpdatePoller`, `TelegramUpdateHandler`, `ReminderScheduler` |
| `audit/` | `AuditEvent`, `AuditRepository`, `AuditService` — append-only лог действий |
| `admin/` | `AdminController` — ADMIN-only эндпоинты |
| `support/` | `SupportController` — SUPPORT/ADMIN эндпоинты |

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

### Эндпоинты Masters

```
GET  /api/v1/public/masters                         — список мастеров (?city=)
GET  /api/v1/public/masters/{id}                    — профиль мастера
GET  /api/v1/public/masters/{id}/slots?date=&serviceId=  — свободные слоты

POST   /api/v1/app/masters/me                       — создать профиль (MASTER)
PUT    /api/v1/app/masters/me                       — обновить профиль (MASTER)
GET    /api/v1/app/masters/me                       — свой профиль (MASTER)
POST   /api/v1/app/masters/me/services              — добавить услугу
PUT    /api/v1/app/masters/me/services/{id}         — обновить услугу
DELETE /api/v1/app/masters/me/services/{id}         — скрыть услугу (soft delete)
PUT    /api/v1/app/masters/me/schedule              — заменить расписание целиком
POST   /api/v1/app/masters/me/portfolio             — добавить фото (max 20)
DELETE /api/v1/app/masters/me/portfolio/{id}        — удалить фото
```

### Эндпоинты Bookings

```
POST   /api/v1/app/bookings                         — создать бронь (CLIENT)
GET    /api/v1/app/bookings                         — свои брони (CLIENT или MASTER)
GET    /api/v1/app/bookings/{id}                    — конкретная бронь
DELETE /api/v1/app/bookings/{id}                    — отменить (CLIENT)
POST   /api/v1/app/bookings/{id}/confirm            — подтвердить (MASTER)
POST   /api/v1/app/bookings/{id}/cancel             — отменить (MASTER)
POST   /api/v1/app/bookings/{id}/complete           — завершить (MASTER)
POST   /api/v1/app/bookings/{id}/no-show            — отметить неявку (MASTER)
```

Статусы брони: `PENDING → CONFIRMED → COMPLETED / NO_SHOW`, `PENDING/CONFIRMED → CANCELLED`.

### Алгоритм свободных слотов

Для `GET /public/masters/{id}/slots?date=&serviceId=`:
1. Загрузить расписание мастера для дня недели
2. Загрузить не-`CANCELLED` бронирования за этот день
3. Итерировать блоки расписания шагами `durationMinutes` — кандидат свободен если не пересекается ни с одной бронью
4. Вернуть `List<SlotDto(startsAt, endsAt)>`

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

**🔻 Squash 2026-06-08:** бывшие V1–V82 схлопнуты в один `V1__baseline.sql`
(pg_dump-снимок схемы + seed-данных свежей PG18+PostGIS3.6 после всех 82 миграций;
parity-verified + весь тест-сьют зелёный). Прод-БД ещё не bootstrap-нута → применяется
чисто. **Новые миграции — с `V2+`** (чистый рестарт нумерации после baseline).
Любую dev/CI БД со старой историей нужно **wipe** (drop+recreate; `flyway repair` не
поможет — другой V1-checksum). Подробно: `docs/runbooks/migration-squash.md`.

`V1__baseline.sql` содержит: 4 расширения (`btree_gist`, `pg_trgm`, `pgcrypto`,
`postgis`), 92 таблицы, 273 индекса, 4 `EXCLUDE USING gist` (анти-двойная-запись),
audit hash-chain (4 функции + 3 триггера), все enum-as-TEXT CHECK, FK-индексы, 56
seed-строк (audit-anchors, Moscow landmarks, legal_documents). Только
`CREATE INDEX` без `CONCURRENTLY` → Flyway гоняет baseline в одной транзакции.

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

Исторические вехи (файлы схлопнуты в baseline, для контекста): V19–V21 деньги →
`BIGINT`; **V24 удалила `subscriptions`** (premium-tier вырезан 2026-04-27);
V25–V32 audit hash-chain + outbox; V39/V40/V65/V66 legal-acceptances +
click-/browse-wrap; V51–V56 email-кампании (§11.5); V71/V72 quiet-hours;
V77–V81 staff-auth governance; V82 `telegram_phone_verified_at`. При изменении
схемы — **только новая** миграция `V2+`, baseline иммутабелен.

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
