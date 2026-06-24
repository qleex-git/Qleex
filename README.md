# Qleex Backend

**Current version: `1.6.0`** ([CHANGELOG](CHANGELOG.md))

[![Backend CI](https://github.com/qleex-git/Qleex/actions/workflows/backend-ci.yml/badge.svg)](https://github.com/qleex-git/Qleex/actions/workflows/backend-ci.yml)
[![release-please](https://github.com/qleex-git/Qleex/actions/workflows/release-please.yml/badge.svg)](https://github.com/qleex-git/Qleex/actions/workflows/release-please.yml)

Kotlin + Spring Boot 4 backend для платформы мгновенной записи к бьюти-мастерам.
API-first: один backend обслуживает Telegram Mini App, Web, Android, iOS, Admin и Support.

**Количественно (2026-06):** 1331 Kotlin-файл · 43 пакета · 537 тест-классов · 66 Flyway-миграций (latest `V67`) · 350+ RBAC-защищённых endpoint-ов · 33 scheduler-а под единым executor-ом.

> **Offline Settlement Mode**: payments rail OFF by default (`app.payments.enabled=false`).
> Бронирования создаются без депозита, оплата — наличными между клиентом и мастером.
> Earnings/revenue display работает; вся PaymentsFeatureFlag-инфраструктура готова к включению.
> См. [`docs/adr/0006-payments-off-by-default-feature-flag.md`](docs/adr/0006-payments-off-by-default-feature-flag.md).

---

## Содержание

- [Что нового (June 2026)](#что-нового-june-2026)
- [Что нового (May 2026)](#что-нового-may-2026)
- [Стек](#стек)
- [Быстрый старт](#быстрый-старт)
- [Переменные окружения](#переменные-окружения)
- [API](#api)
- [Структура пакетов](#структура-пакетов)
- [Миграции БД](#миграции-бд)
- [Ключевые фичи](#ключевые-фичи)
- [Telegram Bot](#telegram-bot)
- [OpenAPI / Swagger UI](#openapi--swagger-ui)
- [Тесты](#тесты)
- [Операции](#операции)
- [Лицензия](#лицензия)

---

## Что нового (June 2026)

Консолидированный июньский релиз [`1.6.0`](CHANGELOG.md) (release-please CI лежал с мая — это ручной cut).
Миграции V48 → V67. Все новые продуктовые фичи — за feature-флагами и **default-OFF** (dark-launch).

| Дата | Что | Где |
|---|---|---|
| 2026-06 | **Master finance module** — P&L (income + retail − COGS − expenses), журнал-касса, salon-payroll (per-staff statements), MoM-дельты, individual occupancy KPI, monthly net-profit trend. V62/V63/V64 | `com.qleex.finance/`, `V62__expense_entries`, `V63__payroll`, `V64__payroll_hardening` |
| 2026-06 | **Inventory / stock ledger** — per-service BOM → авто-COGS → истинная маржа, weighted-average приёмка, поставщики + история закупа, low-stock inbox-alerts, retail-продажи. V45/V47/V51/V53/V56/V57/V59/V60 | `com.qleex.inventory/`, `V45__inventory_items_and_bom` … `V60__retail_sales` |
| 2026-06 | **Off-platform calendar (бесплатный CRM)** — phone-stub клиенты, CSV/vCard/xlsx импорт + undo, мастер-recurring & multi-day записи, waitlist-очередь + manual offer, CalDAV calendar-sync (152-ФЗ PII-policy), registration-time stub-claim «Вы [имя]?». V43/V46/V48/V54/V58 | `com.qleex.clientnotes/`, `com.qleex.waitlist/`, `com.qleex.calendarsync/`, `V43__off_platform_client_model`, `V54__calendar_sync` |
| 2026-06 | **Moderation unblock** — `unblock` BLOCKED-профиля мастера (BLOCKED → APPROVED) + DRAFT-state с пересчётом completeness; pre-publish review-moderation flag; публичный platform-wide testimonial showcase. V67 | `masters/`, `reviews/`, `V67__master_moderation_draft` |
| 2026-06 | **Deposit «по риску»** — детерминированный risk-движок (no-show/late-cancel/new-to-master → HIGH/MEDIUM/LOW + deposit%), reliability-сигнал на CRM-карточке; charge gated `app.payments.enabled`. V49/V50 | `com.qleex.deposit/`, `V49__master_max_bookings_per_day`, `V50__booking_deposit_risk` |
| 2026-06 | **Налоговая копилка** — отображаемый НПД-резерв (калькулятор, без custody денег); partial index для revenue SUM. V55/V61 | `com.qleex.tax/`, `V55__tax_profiles`, `V61__bookings_master_completed_starts_idx` |
| 2026-06 | **AI-контент-студия** — caption-генератор за provider-портом (LLM-сейм, template-провайдер по умолчанию) | `com.qleex.content/` |
| 2026-06 | **FULLY_BOOKED day-state + анти-выгорание** — per-master дневной лимит записей (`effectiveDailyBookingCap`) + recurring weekly breaks (lazy slot-subtraction). V49/V65 | `bookings/`, `V49__master_max_bookings_per_day`, `V65__master_recurring_breaks` |
| 2026-06 | **Versioned credential encryption** — ротируемые ключи (calendar-sync + payouts), dual-format GCM-tag-disambiguated decrypt | `security/VersionedSecretCipher.kt` |
| 2026-06 | **Bug fixes** — session-dedup «Активные сессии» (по device); изоляция per-booking сбоев в 24h reminder-батче; outbox-handler берёт entity-id из payload, не из outbox-event UUID (фикс no-op inventory deduction + inbox deep-links); MATERIALS-vs-COGS double-count в P&L; admin outbox-age как health-indicator | `sessions`, `notifications/`, `common/outbox/`, `finance/`, `admin/` |
| 2026-06 | **SMS отключён полностью** — email-only auth (phone-OTP `404`, SMSC off) | `application-prod.yml` |

См. полный список в [CHANGELOG.md](CHANGELOG.md) (`[1.6.0]`).

---

## Что нового (May 2026)

| Дата | Что | Где |
|---|---|---|
| 2026-05-11 | **Legal Sprint Tier 1+3 закрыт** — Guardrail 1/2/3 (no user creation без acceptance + полный audit trail + no FE-bypass). 31-case `AuthControllerLegalGateTest` HTTP matrix + 3 E2E + 9 a11y axe specs + cookie management в `/settings/privacy` | `com.qleex.legal/`, `e2e/signup-acceptance.spec.ts` |
| 2026-05-11 | **Social Proof chip** — Booking.com-style "Онлайн / N мин назад / N человек в избранном" на каталоге мастеров | `qleex-web/src/components/shared/SocialProofChip.tsx` |
| 2026-05-11 | **Sprint 5 placeholder tooling** — `scripts/legal-substitute.sh` + `docs/legal/PLACEHOLDERS.md` (38 placeholders, ИНН/КПП/ОГРН validation, 10 templates → `dist/legal/`) | `docs/legal/`, `scripts/` |
| 2026-05-09 | **Email infrastructure (Postbox + ECC)** — V45 email_suppression, EmailSuppressionService, MJML templates, webhook bounce/complaint tracking, RFC 3834/2046 compliance, 10MB guard | `notifications/`, `V45__email_suppression.sql` |
| 2026-05-08 | **ФНС НПД partner integration scaffold** — Phase A live (statusnpd.nalog.ru, 2 req/min) + retry scheduler с exponential backoff + InnVerificationPort sealed Result. UI готов; partner cert через `npd@nalog.ru` (2-4 мес) | `com.qleex.fns/`, V42 |
| 2026-05-08 | **Master tax status** — НПД/ИП/ООО + ИНН declaration, ФНС-verified badge, catalog gate hides `NOT_SET` masters | `masters/MasterTaxStatusService.kt`, V41 |
| 2026-05-07 | **I51 Auto-city by IP** — SypexGeo Phase 1 dark-launch (Geolocation API fallback, ~100MB on-disk DB, ms-level lookup) | `cities/sypexgeo/`, `qleex-web/src/lib/city-detection.ts` |
| 2026-05 | **Legal foundation (V39+V40)** — `legal_documents` + `user_legal_acceptances` + `users.gender/birthDate/ageDeclaredAt`; LegalGateService gates все 6 first-time-create paths; ReacceptanceModal на version bump | `com.qleex.legal/`, `V39`+`V40` |

См. полный список изменений в [CHANGELOG.md](CHANGELOG.md).

---

## Стек

| Компонент | Версия |
|---|---|
| Kotlin | 2.1.10, JVM target 23 (JDK 25 supported) |
| Spring Boot | 4.0.6 |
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
Flyway автоматически применяет миграции V1–V67 при старте.

### 4. Сборка и тесты

```bash
./gradlew build              # сборка + тесты
./gradlew build -x test      # без тестов
./gradlew test               # unit тесты (537 тест-классов, ~7 мин)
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

### Legal (152-ФЗ / 289-ФЗ / 422-ФЗ)

```
GET    /api/v1/public/legal/documents              # Текущие версии документов (TERMS / PRIVACY / PD_CONSENT / AGE_DECLARATION / COOKIE / MASTER_TERMS / REFUND_POLICY)
GET    /api/v1/app/legal/acceptances               # История принятых пользователем документов
POST   /api/v1/app/legal/acceptances               # Принять документы (атомарно, audit trail)
GET    /api/v1/app/legal/required                  # Требуется ли re-acceptance после version bump
```

### Авторизованные (Bearer token)

```
GET    /api/v1/app/me                              # Текущий пользователь
PUT    /api/v1/app/me                              # Обновить профиль (name, avatarUrl, gender, birthDate)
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

POST   /api/v1/app/masters/me/tax-status           # Объявить НПД/ИП/ООО + ИНН (async ФНС-verify)
GET    /api/v1/app/masters/me/tax-status           # Текущий tax status + verification state
POST   /api/v1/app/masters/me/fns/bind/intent      # Начать привязку партнёра ФНС НПД (Stub mode до cert)
GET    /api/v1/app/masters/me/fns/status           # Статус привязки + granted permissions
DELETE /api/v1/app/masters/me/fns/bind             # Отвязать партнёра ФНС НПД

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
com/qleex/                              1331 Kotlin-файл, 43 пакета
├── admin/           — ADMIN эндпоинты, салоны, toggle featured, fee promotion
├── analytics/       — Трекинг событий, агрегация, аналитика, alerting
├── audit/           — Append-only лог действий
│   └── chain/       — Hash chain (V25/V26 seq_num + RLS), tamper-evident
├── auth/            — Auth контроллер и сервис
│   ├── dto/         — DTO для всех auth-флоу + RegistrationDataDto (legal gate)
│   ├── oauth/       — Google/Apple OAuth (JWKS-верификация, OFF по умолчанию)
│   ├── otp/         — OTP-сервис (SHA-256 + pepper, rate limit, TTL)
│   ├── sender/      — SmsSender/EmailSender + Mock + SmtpSender + SmscRu/TgGateway
│   └── telegram/    — Telegram Deep-Link auth
├── bookings/        — Бронирования, статусы, слоты, reschedule, recurring
├── bot/             — Telegram Bot: dual polling, уведомления, напоминания, leader election
├── calendarsync/    — CalDAV two-way calendar sync (Yandex360/Apple/generic) + 152-ФЗ PII-policy (flag-OFF)
├── chaos/           — Chaos drill — fault injection harness для production resilience tests
├── chat/            — Per-booking чат (threads, cursor-based) + team chat (salon)
├── cities/          — CityRegistry + SypexGeo IP → city lookup (I51 dark-launch)
├── clientnotes/     — CRM: заметки, теги, алерты клиентов, импорт базы, stub-клиенты
├── common/
│   ├── config/      — CacheConfig (Redis), FlywayConfig, AsyncConfig (bounded auditExecutor + verificationExecutor)
│   ├── exception/   — GlobalExceptionHandler, NotFoundException, BusinessRuleException
│   ├── lock/        — Distributed locking (Redis SET NX EX)
│   ├── outbox/      — Transactional outbox + domain events + handler registry + dead-letter
│   ├── scheduling/  — ScheduledJobExecutor + SchedulerRegistry (/actuator/schedulers)
│   └── response/    — ApiResponse<T>, ErrorCode
├── config/          — OpenApiConfig, WebMvcConfig
├── consent/         — GDPR consent management (processing control + analytics enforcement)
├── content/         — AI-контент-студия: caption-генератор за provider-портом (LLM-сейм, flag-OFF)
├── demand/          — Demand heatmap — плотность записей по day×hour (Tier 2 #10, flag-OFF)
├── deposit/         — Депозит «по риску» — детерминированный risk-движок (V50, charge gated by payments flag)
├── favorites/       — Избранные мастера (CRUD, weighted search)
├── featureflags/    — Feature flag abstraction (см. ADR 0010)
├── finance/         — Финмодуль мастера: P&L, журнал-касса, salon-payroll, MoM-дельты, occupancy KPI (V62/V63/V64, flag-OFF)
├── fns/             — ФНС НПД partner integration (V41+V42)
│   ├── InnVerificationPort.kt + Result   — Sealed Result (Verified/StatusMismatch/Permanent/Transient)
│   ├── FnsNpdStatusAdapter.kt            — Phase A: public statusnpd.nalog.ru (2 req/min, бесплатно)
│   ├── InnVerificationService.kt         — Orchestrator + idempotent + exponential backoff
│   ├── InnVerificationRetryScheduler.kt  — @Scheduled 15min, Pageable LIMIT 50, backoff cap 24h
│   ├── FnsNpdPartnerService.kt           — Stub mode до КПЭ-cert; bind intent + audit
│   └── FnsNpdPartnerController.kt        — POST /bind/intent / GET /status / DELETE /bind
├── giftcards/       — Подарочные сертификаты
├── intake/          — Анкеты перед записью
├── internal/        — Internal endpoints (deploy automation, health probes)
├── inventory/       — Складской учёт: BOM → авто-COGS → маржа, stock-ledger, поставщики, retail (V45/V47/V51/V53/V56–V60, flag-OFF)
├── legal/           — Legal documents (V39+V40) — 152-ФЗ Guardrail 1/2/3
│   ├── LegalDocumentService.kt           — recordAcceptance + withdrawAcceptance + requiresReacceptance
│   ├── LegalGateService.kt               — Gate первичной регистрации (152-ФЗ ст.9)
│   ├── LegalController.kt                — public/legal/documents + app/legal/{acceptances,required}
│   └── LegalRegistrationContext.kt       — Bundle для AuthService.findOrCreateUserWithLegalGate
├── location/        — Geo-search (PostGIS) + address resolution
├── masters/         — Профили, услуги, расписание, портфолио, поиск, vanity URLs, tax status (V41)
├── notifications/   — Inbox, push (Web Push VAPID), email (Postbox + MJML), SMS, Telegram + V45 EmailSuppression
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
├── tax/             — Налоговая копилка: отображаемый НПД-резерв (калькулятор, без custody) (V55, flag-OFF)
├── trust/           — Trust & safety: user restrictions, abuse reports, reviewer-trust
├── users/           — User, UserAuthIdentity, RefreshToken (account deletion 152-ФЗ + gender/birthDate V39)
└── waitlist/        — Листы ожидания (slot matching, offer lifecycle + manual offer)
```

> **Премиум master tier удалён 2026-04-27** (`166365e` + V24 drops `subscriptions` table).
> Будущие paid plans моделируем заново; единый uniform tier сейчас.

---

## Миграции БД

Текущий счётчик: **V1 → V67**. Файлы в `src/main/resources/db/migration/`.
**Номер V52 пропущен намеренно** — раняя V52 этой миграции была потеряна при конкурентной worktree-git-операции, перевыпущена как V54 (см. комментарий в `V54__calendar_sync.sql`).

| Группа | Миграции | Содержимое |
|---|---|---|
| **V1 baseline** | `V1__baseline.sql` | Squashed + hardened schema baseline (pg_dump свежей PG18 + PostGIS 3.6 после всех бывших V1–V82): 92 таблицы, 273 индекса, 4 `EXCLUDE USING gist`, audit hash-chain, enum-as-TEXT CHECK, 56 seed-строк (82 файла → один) |
| **Core** | V2–V12 | avatar_url, staff password, OTP email, profile type, salon-master scheduling, client formulas, live flow, lifecycle, team chat, salon service catalog |
| **Payments / 54-ФЗ** | V13–V18 | T-Bank fiscal receipts, refunds, autopay device trust, payout settings, hold expiry, webhook events |
| **Money widening** | V19–V21 | Int → BIGINT для всех money columns (Int.MAX_VALUE = ~21 475 RUB — overflow risk fixed) |
| **Salons drop** | V22–V24 | bookings.cancelled_at, gift_cards/packages, **V24 drops subscriptions table** (premium tier removed 2026-04-27) |
| **Audit hash chain** | V25–V28 | V25 hash chain, V26 monotonic seq_num + autovacuum tuning, V27 SQL audit fixes, V28 remaining audit deferrals + RLS |
| **Outbox + cleanups** | V29–V32 | V29 outbox dead-letter (F74), V30 drop dead idx_audit_events_chain_head, V31 notification_deliveries content columns (replay), V32 audit lookup indexes (F17+F23) |
| **Platform fee + master meta** | V33–V36 | fee_promotion (T-Bank), master_profile_version, master_rating denormalization, user_preferred_language |
| **Email engagement** | V37–V38 | notification_email_webhook_dedup, notification_email_engagement (open/click tracking) |
| **Legal (152-ФЗ)** | V39–V40 | `legal_documents` + `user_legal_acceptances` + `users.gender/birthDate/ageDeclaredAt`; V40 seed 7 типов документов (TERMS / PRIVACY / PD_CONSENT / AGE_DECLARATION / COOKIE_POLICY / REFUND_POLICY / MASTER_TERMS) |
| **Master tax** | V41–V42 | master_profiles.tax_status + ИНН + ageDeclaredAt; ФНС НПД partner (4 inn-verify columns + 7 partner-binding columns + 3 partial indexes) |
| **Audit indexes (May 2026)** | V43–V44 | missing-indexes audit followups (high-traffic queries) |
| **Email suppression** | V45 | `email_suppressions` table — bounce/complaint dedup, RFC 3834/2046 compliance |
| **Salon FK + rebook keyset** | V46–V47 | V46 `salon_master_services.master_service_id` FK (заменяет name-based fuzzy match под transactional load), V47 partial index `(client_id, master_id, starts_at DESC) WHERE status='COMPLETED'` для `findRebookCandidatesKeyset` scheduler |
| **Off-platform CRM** | V43 · V46 · V48 | V43 off-platform client model (`contact_kind` + stub-provenance), V46 client-import (`imported_visit` + `import_batch` + `client_visit_unified`), V48 import COMMIT-path |
| **Inventory / склад** | V45 · V47 · V51 · V53 · V56–V57 · V59–V60 | V45 materials + per-service BOM, V47 material_consumptions (COGS ledger), V51 analytics covering/partial indexes, V53 append-only stock-movement ledger + receiving + adjustment, V56 suppliers/поставщики + RECEIPT linkage, V57 supplier length CHECKs, V59 reorder-point + expiry, V60 retail product sales + SALE movement |
| **Анти-выгорание + deposit** | V49–V50 | V49 per-master `max_bookings_per_day` (дневной лимит → FULLY_BOOKED day-state), V50 per-booking deposit DECISION (deterministic risk engine — charge gated payments flag) |
| **Calendar-sync (CalDAV)** | V54 · V58 | V54 CalDAV foundation — externally-synced time-blocks + encrypted per-master connection + 152-ФЗ PII-locality flag, V58 pull/scheduler indexes (V52→V54, см. gap-note выше) |
| **Tax / налоговая копилка** | V55 · V61 | V55 per-master НПД-профиль (отображаемый резерв), V61 partial index `bookings(salon_master_id, completed) WHERE COMPLETED` для revenue SUM (DB review HIGH) |
| **Finance module** | V62–V64 | V62 master expense entries (аренда/расходники/реклама/налог/…), V63 salon-staff payroll (per-staff, payment-independent), V64 payroll hardening (dup-statement unique-index, salary-cap, upsert-race) |
| **Scheduling + moderation** | V65 · V67 | V65 per-master recurring weekly breaks (lazy slot-subtraction), V67 master-profile moderation DRAFT state |
| **Review followups** | V44 · V66 | V44 missing-index audit followups (2026-06-22), V66 code-review followups (2026-06-24): inventory inbox CHECK fix (CRITICAL) + FK/constraint hardening |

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
- **152-ФЗ ст.9** — отдельное согласие на ПДн (V40 seed), `LegalGateService` блокирует регистрацию без 4 mandatory acceptances (TERMS + PRIVACY + PD_CONSENT + AGE_DECLARATION). 31-case HTTP matrix test (`AuthControllerLegalGateTest`) + E2E devtools-bypass test (`signup-acceptance.spec.ts`).
- **152-ФЗ deletion** — account deletion 2-phase (24h cooldown + 30-day grace + PII wipe), avatarUrl S3 erasure, erased providers tracking, 90-day analytics retention, 5-year consent_audit retention
- **152-ФЗ ст.22.1** — `S8__responsible-officer-order.md` template + sed-substitute script (`scripts/legal-substitute.sh`)
- **GDPR data export** — JSON+ZIP экспорт всех персональных данных
- **Personal data consent** — processing control layer + per-category banner + `/settings/privacy` revoke UI (закрывает `/legal/cookies` §3 promise)
- **54-ФЗ Receipt** — fiscal receipt model в `payments/fiscal/`, GIFT_CARD/PACKAGE → FULL_PREPAYMENT + AGENT_COMMISSION
- **422-ФЗ НПД** — master tax status (НПД/ИП/ООО), ФНС-verified ИНН badge, дедлайн чека 9-го числа, штрафы НК ст.129.13 (20%/100%). Async verification через `verificationExecutor` (1/2/200) — естественный rate-limit под ФНС 2 req/min cap
- **289-ФЗ (с 01.10.2026)** — `/legal/ranking-policy` + `/legal/dispute-procedure` опубликованы (15+15 SLA, ст.333.36 НК)
- **38-ФЗ ст.18** — marketing opt-in отдельный (unchecked by default), `consentApi.updateAuth({marketing:'GRANTED'})` only when explicit
- **Sprint 5 templates** — `docs/legal/{breach-runbook, rkn-notification-template, internal/S5-S14}.md` с 38 placeholders; `scripts/legal-substitute.sh` подставляет реквизиты после регистрации ИП/ООО → `dist/legal/`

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

- **537 тест-классов** (JUnit 5 + Mockito + MockMvc), полный suite ~7 мин
- **Integration тесты** — Testcontainers: PostgreSQL 18 + Redis 7
- **ArchUnit** — package-by-feature boundary enforcement
- **Notable test matrices:**
  - `AuthControllerLegalGateTest` — 31 cases (6 endpoints × 5 missing-condition scenarios + bonus coercion test)
  - `LegalGateServiceTest` — 15 cases (Guardrail 1 negative-path matrix)
  - `FlywayMigrationIntegrationTest` — все 66 миграций применяются чисто на pristine Postgres 18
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
- **ADRs** (13 records) — [`docs/adr/README.md`](docs/adr/README.md): Spring 4 / Postgres 18 / JWT-refresh / Yandex / dual bots / payments flag / Long money / audit chain / scheduler executor / flag abstraction / marketing-consent gate / react-email migration (0012) / refresh reuse-leeway (0013)

---

## Лицензия

Proprietary. © 2026 Qleex. See [LICENSE](LICENSE).
