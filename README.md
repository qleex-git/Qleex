# Qleex Backend

[![Backend CI](https://github.com/qleex-git/Qleex/actions/workflows/backend-ci.yml/badge.svg)](https://github.com/qleex-git/Qleex/actions/workflows/backend-ci.yml)

Kotlin + Spring Boot 4 backend для платформы мгновенной записи к бьюти-мастерам.
API-first: один backend обслуживает Telegram Mini App, Web, Android, iOS, Admin и Support.

---

## Стек

| Компонент | Версия |
|---|---|
| Kotlin | 2.1.10, JVM target 23 |
| Spring Boot | 4.0.3 |
| Spring Framework | 7.0.5 |
| Gradle | 9.3.1 |
| PostgreSQL | 18 (PostGIS 3.5, порт 5433 в Docker) |
| Redis | 7 |
| Flyway | 11.x |
| Jackson | 3.x |
| jjwt | 0.12.6 |
| nimbus-jose-jwt | 10.0.1 |
| Bucket4j | 8.14.0 |
| resilience4j | 2.2.0 |
| springdoc-openapi | 3.0.1 |
| AWS SDK v2 (S3) | 2.29.52 |
| Sentry | 8.13.0 |
| Micrometer + Prometheus | 1.x |
| Testcontainers | 2.0.3 |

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
./gradlew test               # unit тесты (1760+ тестов)
./gradlew integrationTest    # integration тесты (требует Docker)
./gradlew ktlintCheck        # lint (import ordering, no wildcards)
./gradlew ktlintFormat       # auto-fix lint
```

### 5. Docker (полный стек)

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
com/qleex/                              758 Kotlin-файлов, 30 пакетов
├── admin/           — ADMIN эндпоинты, салоны, toggle featured
├── analytics/       — Трекинг событий, агрегация, аналитика (6 страниц + realtime)
├── audit/           — Append-only лог действий
├── auth/            — Auth контроллер и сервис
│   ├── dto/         — DTO для всех auth-флоу
│   ├── oauth/       — Google/Apple OAuth (JWKS-верификация)
│   ├── otp/         — OTP-сервис (SHA-256, rate limit, TTL)
│   ├── sender/      — SmsSender/EmailSender + Mock-реализации
│   └── telegram/    — Telegram Deep-Link auth
├── bookings/        — Бронирования, статусы, слоты, reschedule, recurring
├── bot/             — Telegram Bot: dual polling, уведомления, напоминания, auto no-show
├── chat/            — Per-booking чат (threads, cursor-based)
├── clientnotes/     — CRM: заметки, теги, алерты клиентов
├── common/
│   ├── config/      — CacheConfig (Redis), FlywayConfig, AsyncConfig
│   ├── exception/   — GlobalExceptionHandler, NotFoundException, BusinessRuleException
│   ├── lock/        — Distributed locking
│   ├── outbox/      — Transactional outbox + domain events + handler registry
│   └── response/    — ApiResponse<T>, ErrorCode
├── config/          — OpenApiConfig, WebMvcConfig
├── consent/         — GDPR consent management (processing control + analytics enforcement)
├── favorites/       — Избранные мастера (CRUD, weighted search)
├── giftcards/       — Подарочные сертификаты
├── intake/          — Анкеты перед записью
├── masters/         — Профили, услуги, расписание, портфолио, поиск, vanity URLs
├── notifications/   — Inbox, push, email, SMS, Telegram — multi-channel delivery
├── packages/        — Пакеты услуг
├── payments/        — T-Bank (prod) / stub (dev), hold/capture, payouts, promo
├── promo/           — Промокоды
├── retention/       — Smart rebook reminders
├── reviews/         — Отзывы, рейтинг, ответ мастера, фото
├── salons/          — Салоны: CRUD, команда, расписание, CRM, аналитика, каталог услуг
├── security/        — JWT, CORS, rate limiting, Turnstile, correlation ID
├── seo/             — Vanity URLs, slug validation
├── storage/         — S3-совместимое хранилище (MinIO / Yandex Object Storage)
├── subscriptions/   — Подписки (FREE/PREMIUM), auto-confirm
├── support/         — SUPPORT эндпоинты, тикеты, SLA
├── users/           — User, UserAuthIdentity, RefreshToken
└── waitlist/        — Листы ожидания (slot matching, offer lifecycle)
```

---

## Миграции БД

| Файл | Содержимое |
|---|---|
| `V1__init.sql` | Полная схема: users, auth, bookings, masters, reviews, payments, subscriptions, salons, analytics, notifications, chat, CRM, consent, geo, promo, retention, waitlist (82 миграции, squashed) |
| `V2__user_avatar.sql` | `users.avatar_url` |
| `V3__staff_password.sql` | Хэширование пароля для staff-auth |
| `V4__otp_email_staff.sql` | OTP для email, staff email |
| `V5__profile_type_and_salon_masters.sql` | profileType (INDIVIDUAL/STAFF), связи салон-мастер |
| `V6__booking_salon_master.sql` | FK booking → salon/master |
| `V7__salon_master_scheduling.sql` | Расписание мастеров салона, team chat |
| `V8__client_formula.sql` | Формулы клиентов, intake forms |
| `V9__live_flow_team_chat.sql` | Live flow, team chat reads |
| `V10__profile_salon_lifecycle.sql` | Lifecycle статусы профиля и салона |
| `V11__team_chat_reads.sql` | Read receipts для team chat |
| `V12__salon_service_catalog.sql` | Централизованный каталог услуг салона |

---

## Ключевые фичи

- **Virtual threads** (Project Loom) — `spring.threads.virtual.enabled: true`
- **Transactional outbox** — надёжная доставка событий (уведомления, domain events)
- **Domain events** — типизированные события с handler registry
- **Full-text search** — pg_trgm + ILIKE fuzzy search, geo-search (PostGIS), каталог фильтров
- **Rate limiting** — Bucket4j по IP (OTP, verify, auth, default)
- **Refresh token rotation** — reuse detection через Redis
- **Device binding** — deviceId привязка refresh token
- **Circuit breaker** — resilience4j для T-Bank с exception classification
- **Observability** — Prometheus metrics, structured JSON logging, correlation ID, Sentry, alert state machine
- **Parallel accounts** — один телефон/email → CLIENT + MASTER (AccountContext)
- **Dual Telegram bots** — @QleexBot (client) + @QleexProBot (master)
- **Telegram Mini App** — auth via `initData`, replay protection, feature flag
- **Account deletion** — 2-phase GDPR (30-day grace period, PII cleanup, S3 cleanup)
- **GDPR data export** — JSON+ZIP
- **Personal data consent** — processing control layer с analytics enforcement
- **Vanity URLs** — `/by-slug/{slug}` для мастеров
- **Subscriptions** — FREE / PREMIUM с auto-confirm
- **Payments** — T-Bank two-stage hold/capture (prod) / stub (dev)
- **Saved payment methods** — CIT autopay, device trust scoring
- **Salons** — полный lifecycle: команда, расписание, CRM, аналитика, каталог услуг
- **Reviews** — отзывы с рейтингом, ответ мастера, фото
- **CRM** — заметки, теги, алерты, формулы, smart labels (VIP, at-risk)
- **Chat** — per-booking threads, cursor-based, team chat для салонов
- **Notifications** — Telegram, email, SMS, push, inbox, deep linking
- **Waitlist** — slot matching, offer lifecycle
- **Cloudflare Turnstile** — CAPTCHA для auth endpoints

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

- **1760+ unit тестов** (JUnit 5 + Mockito + MockMvc), 264 тест-класса
- **Integration тесты** (Testcontainers: PostgreSQL 18 + Redis 7)
- **ArchUnit** — architecture boundary enforcement
- CI: GitHub Actions (JDK 23, PostgreSQL 18, Redis 7)
- OWASP dependency check + Gitleaks + Dependabot
- ktlint: non-regression boundary (import ordering, no wildcards)

---

## Операции

Production runbooks и playbooks для on-call в [`docs/runbooks/`](docs/runbooks/README.md):

- **Incident response**: payments-failing, database-down, redis-down, high-latency, telegram-bot-down, deploy-rollback, disaster-recovery, data-breach, audit-chain-failover, dns-monitoring
- **Routine ops**: on-call rotation, postmortem template, severity matrix
- **Scripts**: `deploy/scripts/` — verify-audit-chain, backfill-audit-hash-chain, fetch-secrets, incident-post, rollback, smoke-test, v27-pre-migration-audit
- **Secrets rotation**: [`docs/secrets-rotation.md`](docs/secrets-rotation.md) — JWT dual-key window, OTP_PEPPER, T-Bank credentials, S3 keys
- **Status page**: [`docs/status-page.md`](docs/status-page.md) — Upptime + UptimeRobot setup
- **Disaster recovery**: RTO 1h / RPO 5min — see `docs/runbooks/disaster-recovery.md`

---

## Лицензия

Proprietary. © 2026 Qleex. See [LICENSE](LICENSE).
