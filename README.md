# Qleex Backend

**Current version: `1.5.0`** ([CHANGELOG](CHANGELOG.md))

[![Backend CI](https://github.com/qleex-git/Qleex/actions/workflows/backend-ci.yml/badge.svg)](https://github.com/qleex-git/Qleex/actions/workflows/backend-ci.yml)
[![release-please](https://github.com/qleex-git/Qleex/actions/workflows/release-please.yml/badge.svg)](https://github.com/qleex-git/Qleex/actions/workflows/release-please.yml)

Kotlin + Spring Boot 4 backend для платформы мгновенной записи к бьюти-мастерам.
API-first: один backend обслуживает Telegram Mini App, Web, Android, iOS, Admin и Support.

> **Offline Settlement Mode**: payments rail OFF by default (`app.payments.enabled=false`).
> Бронирования создаются без депозита, оплата — наличными между клиентом и мастером.
> Earnings/revenue display работает; вся PaymentsFeatureFlag-инфраструктура готова к включению.
> См. [`docs/adr/0006-payments-off-by-default-feature-flag.md`](docs/adr/0006-payments-off-by-default-feature-flag.md).

---

## Стек

| Компонент | Версия |
|---|---|
| Kotlin | 2.1.10, JVM target 23 (JDK 25 supported) |
| Spring Boot | 4.0.3 |
| Spring Framework | 7.0.5 |
| Gradle | 9.3.1 |
| PostgreSQL | 18 (PostGIS 3.6, порт 5433 в Docker) |
| Redis | 7 |
| Flyway | 11.x (через Boot BOM) |
| Jackson | 3.x (`tools.jackson`, ISO-8601 default) |
| jjwt | 0.12.6 |
| nimbus-jose-jwt | 10.0.1 |
| Bucket4j | 8.17.0 |
| resilience4j | 2.2.0 (на всех external integrations) |
| springdoc-openapi | 3.0.1 |
| AWS SDK v2 (S3) | 2.42.8 |
| Sentry | 8.13.0 (с PII scrubber) |
| Micrometer + Prometheus | 1.x |
| Testcontainers | 2.0.3 |
| OpenTofu / Yandex Cloud provider | 1.x (IaC: vpc/vm/pg/redis/s3/lockbox/dns) |
| Loki + Promtail + Grafana | log aggregation stack |

---

## Быстрый старт

### 1. Требования

- JDK 23+ (JVM target 23, JDK 25 работает)
- Docker + Docker Compose
- (опционально) Telegram Bot Token

### 2. Запуск инфраструктуры

```bash
docker-compose up -d
```

PostgreSQL на `localhost:5433`, Redis на `localhost:6379`.
База `qleex`, пользователь `qleex`, пароль `qleex`.

### 3. Запуск приложения

```bash
./gradlew bootRun --args='--spring.profiles.active=local'
```

Приложение стартует на `http://localhost:8080`.
Flyway автоматически применяет миграции V1–V12 при старте.

### 4. Сборка и тесты

```bash
./gradlew build              # сборка + тесты
./gradlew build -x test      # без тестов
./gradlew test               # unit тесты (264+ тест-классов, ~7 мин)
./gradlew integrationTest    # integration тесты (Testcontainers + Docker)
./gradlew ktlintCheck        # lint (import ordering, no wildcards)
./gradlew ktlintFormat       # auto-fix lint
```

### 5. Релизы

Версии и теги управляются автоматически через [release-please](https://github.com/googleapis/release-please).
Пушите conventional commits (`feat:` → MINOR, `fix:` → PATCH, `feat!:` → MAJOR), workflow открывает
release-PR с CHANGELOG-обновлением, при merge создаёт `vX.Y.Z` git tag + GitHub Release.
**Не делайте** ручные `chore: bump version` или `git tag -a` — release-please перепутается.
**Merge release-PR через `gh pr merge --merge`** (не `--squash`: ломает auto-tag).

### 6. Docker (полный стек)

```bash
docker compose --profile full up -d        # backend + frontend + postgres + redis
docker compose --profile monitoring up -d  # + prometheus + grafana + pgadmin + minio
```

---

## Переменные окружения

| Переменная | По умолчанию | Описание |
|---|---|---|
| `DATABASE_URL` | `jdbc:postgresql://localhost:5433/qleex` | JDBC URL |
| `DATABASE_USERNAME` | `qleex` | Пользователь БД |
| `DATABASE_PASSWORD` | `qleex` | Пароль БД |
| `REDIS_HOST` | `localhost` | Хост Redis |
| `REDIS_PORT` | `6379` | Порт Redis |
| `JWT_SECRET` | (дев-секрет) | Секрет для подписи JWT, минимум 32 символа |
| `JWT_SECONDARY_SECRET` | — | Secondary key для rotation window (gradual key rollover) |
| `OTP_PEPPER` | (дев-перец) | OTP hash pepper, минимум 32 символа |
| `PAYMENTS_ENABLED` | `false` | Главный флаг payments rail. См. `PaymentsFeatureFlag` + `@OnPaymentsEnabled` |
| `S3_CORS_ORIGINS` | (must set) | `*` для local/CI, явный список для prod (`@NotBlank` fail-fast) |
| `TELEGRAM_CLIENT_BOT_TOKEN` | — | Токен клиентского бота (@QleexBot) |
| `TELEGRAM_CLIENT_BOT_USERNAME` | `QleexBot` | Username клиентского бота |
| `TELEGRAM_MASTER_BOT_TOKEN` | — | Токен мастерского бота (@QleexProBot) |
| `TELEGRAM_MASTER_BOT_USERNAME` | `QleexProBot` | Username мастерского бота |
| `GOOGLE_CLIENT_ID` | — | Google OAuth client ID (OFF по умолчанию) |
| `APPLE_CLIENT_ID` | — | Apple OAuth client ID (OFF по умолчанию) |
| `SENTRY_DSN` | — | Sentry DSN (опционально) |
| `TURNSTILE_ENABLED` | `false` | Cloudflare Turnstile CAPTCHA |
| `TURNSTILE_SECRET_KEY` | — | Turnstile secret key |
| `PAYMENT_PROVIDER` | `STUB` | Провайдер платежей (STUB / TBANK) |
| `S3_ENDPOINT` | `http://localhost:9000` | S3/MinIO эндпоинт |
| `S3_BUCKET` | `qleex` | Бакет для медиафайлов |
| `SMTP_HOST` | `smtp.yandex.ru` | SMTP хост (для email OTP) |

---

## API

### Auth (публичные)

```
POST /api/v1/auth/phone/request          # OTP на телефон { phone }
POST /api/v1/auth/phone/verify           # Проверка OTP { phone, code, deviceId? } → токены
POST /api/v1/auth/email/request          # OTP на email { email }
POST /api/v1/auth/email/verify           # Проверка OTP { email, code, deviceId? } → токены
POST /api/v1/auth/telegram               # Telegram Mini App { initData } → токены
POST /api/v1/auth/telegram/intent        # Deep-link сессия → { sessionToken, deepLink }
POST /api/v1/auth/telegram/verify        # Deep-link OTP { sessionToken, code } → токены
POST /api/v1/auth/google                 # Google OAuth { idToken } → токены (OFF по умолчанию)
POST /api/v1/auth/apple                  # Apple OAuth { idToken } → токены (OFF по умолчанию)
POST /api/v1/auth/refresh                # Ротация refresh token { refreshToken }
```

### Публичные

```
GET  /api/v1/public/masters                    # Мастера (?city=&q=&sort=&featured=&category=)
GET  /api/v1/public/masters/{id}               # Профиль мастера
GET  /api/v1/public/masters/by-slug/{slug}     # Профиль по vanity URL
GET  /api/v1/public/masters/{id}/slots         # Слоты (?date=&serviceId=)
GET  /api/v1/public/masters/{id}/reviews       # Отзывы
GET  /api/v1/public/masters/{id}/availability  # Доступность (?from=&to=, max 90 дней)
GET  /api/v1/public/salons/{id}                # Салон
GET  /api/v1/public/cities                     # Список городов
```

### Авторизованные (Bearer token)

```
GET    /api/v1/app/me                              # Текущий пользователь
PUT    /api/v1/app/me                              # Обновить профиль (name, avatarUrl)
DELETE /api/v1/app/me                              # Запросить удаление аккаунта
POST   /api/v1/app/me/restore                      # Отменить удаление
POST   /api/v1/app/me/data-export                  # GDPR экспорт данных (JSON+ZIP)

POST   /api/v1/app/masters/me                      # Создать профиль мастера
PUT    /api/v1/app/masters/me                      # Обновить профиль
GET    /api/v1/app/masters/me                      # Свой профиль
GET    /api/v1/app/masters/me/stats                # Статистика мастера
POST   /api/v1/app/masters/me/services             # Добавить услугу
PUT    /api/v1/app/masters/me/services/{id}        # Обновить услугу
DELETE /api/v1/app/masters/me/services/{id}        # Скрыть услугу (soft delete)
PUT    /api/v1/app/masters/me/schedule             # Заменить расписание
POST   /api/v1/app/masters/me/portfolio            # Добавить фото (max 20)
DELETE /api/v1/app/masters/me/portfolio/{id}       # Удалить фото
PUT    /api/v1/app/masters/me/slug                 # Установить vanity URL
GET    /api/v1/app/masters/me/slug/check           # Проверить доступность slug
GET    /api/v1/app/masters/me/earnings             # Доходы (?from=&to=)
PUT    /api/v1/app/masters/me/vacation             # Установить отпуск
DELETE /api/v1/app/masters/me/vacation             # Отменить отпуск
PUT    /api/v1/app/masters/me/buffer               # Установить буфер между записями

POST   /api/v1/app/bookings                        # Создать запись
GET    /api/v1/app/bookings                        # Мои записи (?status=)
GET    /api/v1/app/bookings/{id}                   # Запись по ID
DELETE /api/v1/app/bookings/{id}                   # Отменить (клиент)
POST   /api/v1/app/bookings/{id}/confirm           # Подтвердить (мастер)
POST   /api/v1/app/bookings/{id}/cancel            # Отменить (мастер)
POST   /api/v1/app/bookings/{id}/complete          # Завершить (мастер)
POST   /api/v1/app/bookings/{id}/no-show           # Неявка (мастер)
POST   /api/v1/app/bookings/{id}/arrive            # Клиент прибыл (мастер)
POST   /api/v1/app/bookings/{id}/reschedule        # Перенести запись

POST   /api/v1/app/reviews                         # Оставить отзыв
POST   /api/v1/app/reviews/{id}/reply              # Ответ мастера на отзыв

GET    /api/v1/app/favorites                       # Список избранных
POST   /api/v1/app/favorites/{masterId}            # Добавить в избранное
DELETE /api/v1/app/favorites/{masterId}            # Убрать из избранного

GET    /api/v1/app/salons/me                       # Свой салон
POST   /api/v1/app/salons/me                       # Создать салон
PUT    /api/v1/app/salons/me                       # Обновить салон
POST   /api/v1/app/salons/me/masters/{userId}      # Добавить мастера
DELETE /api/v1/app/salons/me/masters/{userId}      # Убрать мастера
```

### Admin / Support

```
GET    /api/v1/admin/stats                         # Статистика платформы
GET    /api/v1/admin/users                         # Пользователи
GET    /api/v1/admin/users/{id}                    # Детали пользователя
PATCH  /api/v1/admin/users/{id}/role               # Изменить роль
PATCH  /api/v1/admin/users/{id}/status             # ACTIVE | SUSPENDED | BANNED
GET    /api/v1/admin/bookings                      # Все записи
GET    /api/v1/admin/audit                         # Аудит лог
PATCH  /api/v1/admin/masters/{id}/featured         # Рекомендуемый мастер
GET    /api/v1/admin/analytics/*                   # Аналитика (overview, bookings, users, masters, services, funnel, realtime)
GET    /api/v1/admin/payments                      # Платежи
GET    /api/v1/admin/payouts                       # Выплаты мастерам
GET    /api/v1/admin/salons                        # Салоны (управление)

GET    /api/v1/support/bookings                    # Записи (чтение)
GET    /api/v1/support/users                       # Пользователи (чтение)
GET    /api/v1/support/tickets                     # Тикеты поддержки
```

### Формат ответа

```json
{
  "success": true,
  "data": { ... },
  "message": null,
  "error": null,
  "errorCode": null
}
```

Ошибки содержат machine-readable `errorCode`:
`VALIDATION_ERROR`, `NOT_FOUND`, `BUSINESS_RULE`, `UNAUTHORIZED`, `FORBIDDEN`,
`RATE_LIMITED`, `OTP_EXPIRED`, `OTP_MAX_ATTEMPTS`, `OTP_RATE_LIMITED`,
`OAUTH_PROVIDER_DISABLED`, `INTERNAL_ERROR`.

### RBAC

| Префикс | Доступ |
|---|---|
| `/api/v1/auth/**` | Публичный |
| `/api/v1/public/**` | Публичный |
| `/api/v1/app/**` | CLIENT, MASTER |
| `/api/v1/support/**` | SUPPORT, ADMIN |
| `/api/v1/admin/**` | ADMIN |

Роли: `CLIENT`, `MASTER`, `ADMIN`, `SUPPORT`.

---

## Структура пакетов

```
com/qleex/                              760+ Kotlin-файлов, 30 пакетов
├── admin/           — ADMIN эндпоинты, салоны, toggle featured
├── analytics/       — Трекинг событий, агрегация, аналитика, alerting
├── audit/           — Append-only лог действий
│   └── chain/       — Hash chain (V25/V26 seq_num + RLS), tamper-evident
├── auth/            — Auth контроллер и сервис
│   ├── dto/         — DTO для всех auth-флоу
│   ├── oauth/       — Google/Apple OAuth (JWKS-верификация, OFF по умолчанию)
│   ├── otp/         — OTP-сервис (SHA-256 + pepper, rate limit, TTL)
│   ├── sender/      — SmsSender/EmailSender + Mock + SmtpSender + SmscRu/TgGateway
│   └── telegram/    — Telegram Deep-Link auth
├── bookings/        — Бронирования, статусы, слоты, reschedule, recurring
├── bot/             — Telegram Bot: dual polling, уведомления, напоминания, leader election
├── chat/            — Per-booking чат (threads, cursor-based) + team chat (salon)
├── clientnotes/     — CRM: заметки, теги, алерты клиентов
├── common/
│   ├── config/      — CacheConfig (Redis), FlywayConfig, AsyncConfig (bounded auditExecutor)
│   ├── exception/   — GlobalExceptionHandler, NotFoundException, BusinessRuleException
│   ├── lock/        — Distributed locking (Redis SET NX EX)
│   ├── outbox/      — Transactional outbox + domain events + handler registry + dead-letter
│   ├── scheduling/  — ScheduledJobExecutor + SchedulerRegistry (/actuator/schedulers)
│   └── response/    — ApiResponse<T>, ErrorCode
├── config/          — OpenApiConfig, WebMvcConfig
├── consent/         — GDPR consent management (processing control + analytics enforcement)
├── favorites/       — Избранные мастера (CRUD, weighted search)
├── giftcards/       — Подарочные сертификаты
├── intake/          — Анкеты перед записью
├── masters/         — Профили, услуги, расписание, портфолио, поиск, vanity URLs
├── notifications/   — Inbox, push (Web Push VAPID), email, SMS, Telegram — multi-channel
├── packages/        — Пакеты услуг
├── payments/        — T-Bank (prod) / stub (dev), hold/capture, autopay, refunds
│   ├── fiscal/      — 54-ФЗ Receipt model (extracted в W3.9 part 2)
│   ├── payout/      — Master payouts (separate `app.payouts.enabled` flag)
│   ├── provider/    — TBankSigner, PaymentProvider abstraction
│   ├── webhook/     — T-Bank notifications (Token-first auth, IP allowlist informational)
│   ├── PaymentsFeatureFlag.kt — single-source-of-truth (require / isEnabled)
│   └── OnPaymentsEnabled.kt — composed @Component @ConditionalOnProperty meta-annotation
├── promo/           — Промокоды
├── retention/       — Retention policies (audit, analytics, consent_audit) + smart rebook
├── reviews/         — Отзывы, рейтинг, ответ мастера, фото
├── salons/          — Салоны: CRUD, команда, расписание, CRM, аналитика, каталог услуг
├── security/        — JWT (dual-key rotation), CORS, rate limiting, Turnstile, XFF rightmost
├── seo/             — Vanity URLs, slug validation
├── storage/         — S3-совместимое хранилище (MinIO / Yandex Object Storage)
├── support/         — SUPPORT эндпоинты, тикеты, SLA
├── users/           — User, UserAuthIdentity, RefreshToken (account deletion 152-ФЗ)
└── waitlist/        — Листы ожидания (slot matching, offer lifecycle)
```

> **Премиум master tier удалён 2026-04-27** (`166365e` + V24 drops `subscriptions` table).
> Будущие paid plans моделируем заново; единый uniform tier сейчас.

---

## Миграции БД

Текущий счётчик: **V1 → V32**. Файлы в `src/main/resources/db/migration/`.

| Группа | Миграции | Содержимое |
|---|---|---|
| **V1 init** | `V1__init.sql` | Squashed initial schema: users, auth, bookings, masters, reviews, payments, salons, analytics, notifications, chat, CRM, consent, geo, promo, retention, waitlist (82 файла → один) |
| **Core** | V2–V12 | avatar_url, staff password, OTP email, profile type, salon-master scheduling, client formulas, live flow, lifecycle, team chat, salon service catalog |
| **Payments / 54-ФЗ** | V13–V18 | T-Bank fiscal receipts, refunds, autopay device trust, payout settings, hold expiry, webhook events |
| **Money widening** | V19–V21 | Int → BIGINT для всех money columns (Int.MAX_VALUE = ~21 475 RUB — overflow risk fixed) |
| **Salons drop** | V22–V24 | bookings.cancelled_at, gift_cards/packages, **V24 drops subscriptions table** (premium tier removed 2026-04-27) |
| **Audit hash chain** | V25–V28 | V25 hash chain, V26 monotonic seq_num + autovacuum tuning, V27 SQL audit fixes, V28 remaining audit deferrals + RLS |
| **Outbox dead-letter** | V29 | retry_count + dead_lettered_at + partial index (F74 audit) |
| **Index cleanup** | V30 | Drop dead `idx_audit_events_chain_head` (was unused after V26 seq_num seal) |
| **Notification content** | V31 | subject + html_body + plain_body + text_body на notification_deliveries (replays no longer send empty messages) |
| **Audit lookups** | V32 | action+created_at + entity_type+entity_id partial indexes (F17+F23) |

Все enum-ы хранятся как `TEXT` с `CHECK`-ограничениями. Двойная запись предотвращается на уровне БД:
`EXCLUDE USING GIST (master_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&) WHERE status != 'CANCELLED'`.

---

## Ключевые фичи

### Архитектура и production
- **Virtual threads** (Project Loom) — `spring.threads.virtual.enabled: true`
- **Transactional outbox** — надёжная доставка событий + dead-letter (V29) + retry с persisted body (V31)
- **Domain events** — типизированные события с handler registry
- **ScheduledJobExecutor + SchedulerRegistry** — все 33+ scheduler-а через единый executor с `/actuator/schedulers`
- **Circuit breaker** — resilience4j на ВСЕХ external integrations (T-Bank, S3, Telegram, Sentry, SMS providers)
- **Observability** — Prometheus metrics, structured JSON logging, correlation ID, Sentry (с PII scrubber), alert state machine
- **Log aggregation** — Loki + Promtail + Grafana datasource + 4 LogQL alerts (I20)
- **IaC** — OpenTofu + Yandex Cloud modules (vpc/vm/pg/redis/s3/lockbox/dns) + Terraform Plan/Apply CI

### Auth и безопасность
- **JWT dual-key rotation** — primary + secondary с graceful key window
- **Refresh token rotation** — reuse detection через Redis, device binding
- **OTP** — SHA-256 + pepper, rate limit (3 req / 10 min), 5 попыток, TTL 5 мин
- **Parallel accounts** — один телефон/email → CLIENT + MASTER (`AccountContext` + `X-Registration-Context`)
- **Cloudflare Turnstile** — CAPTCHA на auth endpoints
- **Audit hash chain** — V25/V26 tamper-evident, RLS для erasure
- **CORS / CSP / XFF** — config-driven origins, fail-fast, rightmost-IP parsing (anti-spoof)
- **Per-user upload rate limit** — Bucket4j + magic-bytes validation + size guard

### Compliance
- **152-ФЗ** — account deletion 2-phase (24h cooldown + 30-day grace + PII wipe), avatarUrl S3 erasure, erased providers tracking, 90-day analytics retention, 5-year consent_audit retention
- **GDPR data export** — JSON+ZIP экспорт всех персональных данных
- **Personal data consent** — processing control layer с analytics enforcement
- **54-ФЗ Receipt** — fiscal receipt model в `payments/fiscal/`, GIFT_CARD/PACKAGE → FULL_PREPAYMENT + AGENT_COMMISSION

### Платежи
- **PaymentsFeatureFlag (single source of truth)** — `paymentsFlag.require()` для гейтов, `@OnPaymentsEnabled` для bean-уровня. См. [`docs/adr/0006-payments-off-by-default-feature-flag.md`](docs/adr/0006-payments-off-by-default-feature-flag.md), [`docs/adr/0010-feature-flag-abstraction.md`](docs/adr/0010-feature-flag-abstraction.md)
- **T-Bank** — two-stage hold/capture, fiscal receipts, refund reconciliation, autopay (CIT) с device trust scoring
- **Webhook** — Token-first auth (HMAC), IP allowlist informational, OrderId fallback, dead-letter outbox
- **Money** — Long (рубли в API, копейки в БД); см. [`docs/adr/0007-money-as-long-kopecks.md`](docs/adr/0007-money-as-long-kopecks.md)
- **Retention schedulers** (Binding/DeviceTrust/Reconfirm/Package/GiftCard expiration) — НЕ под `@OnPaymentsEnabled`: крутятся всегда, иначе legacy TTL-rows zombie

### Booking / каталог
- **Slot calculation** — vacation > exception > weekly priority, GIST exclude constraint
- **Booking lifecycle** — PENDING → CONFIRMED → CLIENT_ARRIVED → COMPLETED / NO_SHOW / CANCELLED
- **Recurring bookings** — series generation, auto-scheduling
- **Multi-service** — line items, bundle resolver, combined slot validation
- **Reschedule** — 3-step с conflict recovery, blocked states
- **Full-text search** — pg_trgm + GIN, geo-search (PostGIS), каталог фильтров (price/rating/category/distance)
- **Vanity URLs** — `/by-slug/{slug}` для мастеров

### Telegram / уведомления
- **Dual Telegram bots** — @QleexBot (client) + @QleexProBot (master)
- **Telegram Mini App** — auth via `initData` HMAC + replay protection
- **Web Push** (VAPID), email, SMS, Telegram, in-app inbox — multi-channel delivery
- **Smart rebooking reminders** + waitlist (slot matching, offer lifecycle)

### Салоны / CRM
- **Salons** — полный lifecycle: команда, расписание, CRM, аналитика, каталог услуг
- **CRM** — заметки, теги, алерты, формулы, smart labels (VIP, at-risk, birthday)
- **Reviews** — отзывы с рейтингом, ответ мастера, фото
- **Chat** — per-booking threads, cursor-based, team chat для салонов

---

## Telegram Bot

- **Dual bots** — @QleexBot (клиент) + @QleexProBot (мастер)
- **Long polling** — daemon threads, стартуют при запуске
- **Уведомления**: новая запись (мастеру), подтверждение/отмена (клиенту/мастеру), напоминания (24ч и 1ч)
- **Deep-link auth**: `/start login_<token>` → OTP в чат
- **Link account**: `/start link_<token>` → привязка Telegram к аккаунту
- **Auto no-show**: автоматическая отметка неявки
- **setChatMenuButton**: настройка кнопки меню при `/start`
- Если токены ботов не заданы — polling отключается автоматически

---

## OpenAPI / Swagger UI

| URL | Описание |
|---|---|
| `http://localhost:8080/swagger-ui.html` | Интерактивная документация |
| `http://localhost:8080/v3/api-docs` | JSON-схема для генерации клиентов |

---

## Тесты

- **264+ тест-классов** (JUnit 5 + Mockito + MockMvc), полный suite ~7 мин
- **Integration тесты** — Testcontainers: PostgreSQL 18 + Redis 7
- **ArchUnit** — package-by-feature boundary enforcement
- **CI**: GitHub Actions — Backend CI / release-please / Deploy / Terraform Plan/Apply
  - JDK 23, PostgreSQL 18 (postgis/postgis:18-3.6), Redis 7
- **Supply chain (W4)**: Gitleaks + Trivy CVE (HIGH/CRITICAL gate) + Cosign keyless verify (owner-pinned regex) + SBOM (CycloneDX) + Dependabot
- **Static analysis**: Semgrep (Kotlin/Java/Spring rule packs, advisory) + ktlint (import ordering, no wildcards)
- **Quarterly k6 load test** — `.github/workflows/k6-load.yml` cron + on-demand drill mode (I47)
- **CodeQL** — workflow присутствует, на `workflow_dispatch:` only (требует GHAS, см. [`infra-ci-gotchas`](#))

---

## Операции

Production runbooks и playbooks для on-call в [`docs/runbooks/`](docs/runbooks/README.md):

- **Incident response** (11 runbooks): payments-failing, database-down, redis-down, high-latency, telegram-bot-down, deploy-rollback, disaster-recovery, data-breach, audit-chain-failover, dns-monitoring, on-call rotation
- **Postmortem template** + severity matrix
- **Ops checklists** (15 файлов в [`docs/ops-checklists/`](docs/ops-checklists/README.md)): T-Bank merchant onboarding, BotFather × 2 ботов, Yandex Cloud bootstrap, Yandex Mail SMTP, DNS cutover, Cloudflare Turnstile, Sentry project, SMS.ru / TG Gateway, DaData token, GA4, Google/Apple OAuth, Qrator WAF, pentest+bug-bounty
- **Legal templates** ([`docs/legal/`](docs/legal/README.md)): RKN breach notification (152-ФЗ ст. 21 §3.1 24h+72h), user breach email, DPA template
- **Scripts**: `deploy/scripts/` — verify-audit-chain, backfill-audit-hash-chain, fetch-secrets, incident-post, rollback, smoke-test, v27-pre-migration-audit, gen-secrets, gen-vapid, backup-cold + cron, check-backup-freshness
- **Secrets rotation**: [`docs/secrets-rotation.md`](docs/secrets-rotation.md) — JWT dual-key window, OTP_PEPPER, T-Bank credentials, S3 keys, VAPID
- **Status page**: [`docs/status-page.md`](docs/status-page.md) — Upptime + UptimeRobot setup (deploy/upptime/ templates)
- **Disaster recovery**: RTO 1h / RPO 5min — см. `docs/runbooks/disaster-recovery.md`
- **ADRs** (10 records) — [`docs/adr/README.md`](docs/adr/README.md): Spring 4 / Postgres 18 / JWT-refresh / Yandex / dual bots / payments flag / Long money / audit chain / scheduler executor / flag abstraction

---

## Лицензия

Proprietary. © 2026 Qleex. See [LICENSE](LICENSE).
