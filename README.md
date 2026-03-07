# Qleex Backend

[![Backend CI](https://github.com/qleex-com/Qleex/actions/workflows/backend-ci.yml/badge.svg)](https://github.com/qleex-com/Qleex/actions/workflows/backend-ci.yml)

Kotlin + Spring Boot 4 backend для платформы мгновенной записи к бьюти-мастерам.
API-first: один backend обслуживает Telegram Mini App, Web, Android, iOS, Admin и Support.

---

## Стек

| Компонент | Версия |
|---|---|
| Kotlin | 2.1.10, JVM target 23 |
| Spring Boot | 4.0.3 |
| Spring Framework | 7.0.5 |
| PostgreSQL | 18 (порт 5433 в Docker) |
| Redis | 7 |
| Flyway | 11.x |
| Jackson | 3.x |
| jjwt | 0.12.6 |
| nimbus-jose-jwt | 10.0.1 |
| Bucket4j | 8.14.0 |
| springdoc-openapi | 3.0.1 |
| Sentry | 8.13.0 |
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
Flyway автоматически применяет миграции V1–V29 при старте.

### 4. Сборка и тесты

```bash
./gradlew build              # сборка + тесты
./gradlew build -x test      # без тестов
./gradlew test               # unit тесты (590 тестов)
./gradlew integrationTest    # integration тесты (29 тестов, требует Docker)
```

### 5. Docker (полный стек)

```bash
docker compose --profile full up -d        # backend + frontend + postgres + redis
docker compose --profile monitoring up -d  # + prometheus + grafana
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
| `TELEGRAM_BOT_TOKEN` | — | Токен бота (auth + уведомления) |
| `TELEGRAM_BOT_USERNAME` | `QleexBot` | Username бота без @ |
| `TELEGRAM_MINI_APP_URL` | — | URL Mini App |
| `GOOGLE_CLIENT_ID` | — | Google OAuth client ID |
| `APPLE_CLIENT_ID` | — | Apple OAuth client ID |
| `SENTRY_DSN` | — | Sentry DSN (опционально) |
| `TURNSTILE_ENABLED` | `false` | Cloudflare Turnstile CAPTCHA |
| `TURNSTILE_SECRET_KEY` | — | Turnstile secret key |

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
GET  /api/v1/public/masters                   # Мастера (?city=&q=&sort=&featured=)
GET  /api/v1/public/masters/{id}              # Профиль мастера
GET  /api/v1/public/masters/by-slug/{slug}   # Профиль по vanity URL
GET  /api/v1/public/masters/{id}/slots        # Слоты (?date=&serviceId=)
GET  /api/v1/public/masters/{id}/reviews      # Отзывы
GET  /api/v1/public/salons/{id}               # Салон
```

### Авторизованные (Bearer token)

```
GET    /api/v1/app/me                              # Текущий пользователь
PUT    /api/v1/app/me                              # Обновить профиль
DELETE /api/v1/app/me                              # Запросить удаление аккаунта
POST   /api/v1/app/me/restore                      # Отменить удаление

POST   /api/v1/app/masters/me                      # Создать профиль мастера
PUT    /api/v1/app/masters/me                      # Обновить профиль
GET    /api/v1/app/masters/me                      # Свой профиль
POST   /api/v1/app/masters/me/services             # Добавить услугу
PUT    /api/v1/app/masters/me/services/{id}        # Обновить услугу
DELETE /api/v1/app/masters/me/services/{id}        # Скрыть услугу (soft delete)
PUT    /api/v1/app/masters/me/schedule             # Заменить расписание
POST   /api/v1/app/masters/me/portfolio            # Добавить фото (max 20)
DELETE /api/v1/app/masters/me/portfolio/{id}       # Удалить фото
PUT    /api/v1/app/masters/me/slug                 # Установить vanity URL
GET    /api/v1/app/masters/me/slug/check           # Проверить доступность slug
GET    /api/v1/app/masters/me/earnings             # Доходы (?from=&to=)

POST   /api/v1/app/bookings                        # Создать запись
GET    /api/v1/app/bookings                        # Мои записи
GET    /api/v1/app/bookings/{id}                   # Запись по ID
DELETE /api/v1/app/bookings/{id}                   # Отменить (клиент)
POST   /api/v1/app/bookings/{id}/confirm           # Подтвердить (мастер)
POST   /api/v1/app/bookings/{id}/cancel            # Отменить (мастер)
POST   /api/v1/app/bookings/{id}/complete          # Завершить (мастер)
POST   /api/v1/app/bookings/{id}/no-show           # Неявка (мастер)

POST   /api/v1/app/reviews                         # Оставить отзыв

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

GET    /api/v1/support/bookings                    # Записи (чтение)
GET    /api/v1/support/users                       # Пользователи (чтение)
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
com/qleex/
├── admin/           — ADMIN эндпоинты, toggle featured
├── analytics/       — Трекинг событий, агрегация, аналитика
├── audit/           — Append-only лог действий
├── auth/            — Auth контроллер и сервис
│   ├── dto/         — DTO для всех auth-флоу
│   ├── oauth/       — Google/Apple OAuth (JWKS-верификация)
│   ├── otp/         — OTP-сервис (SHA-256, rate limit, TTL)
│   ├── sender/      — SmsSender/EmailSender + Mock-реализации
│   └── telegram/    — Telegram Deep-Link auth
├── bookings/        — Бронирования, статусы, слоты
├── bot/             — Telegram Bot: polling, уведомления, напоминания, auto no-show
├── common/
│   ├── config/      — CacheConfig (Redis)
│   ├── exception/   — GlobalExceptionHandler, NotFoundException, BusinessRuleException
│   ├── outbox/      — Transactional outbox + domain events + handler registry
│   └── response/    — ApiResponse<T>, ErrorCode
├── config/          — AsyncConfig, FlywayConfig, OpenApiConfig
├── masters/         — Профили, услуги, расписание, портфолио, поиск
├── payments/        — Платежи (stub-провайдер)
├── reviews/         — Отзывы с рейтингом
├── salons/          — Салоны (создание, управление мастерами)
├── security/        — JWT, CORS, rate limiting, Turnstile, correlation ID
├── subscriptions/   — Подписки (FREE/PREMIUM), auto-confirm
├── support/         — SUPPORT эндпоинты
└── users/           — User, UserAuthIdentity, RefreshToken, WhoamiController
```

---

## Миграции БД

| Файл | Содержимое |
|---|---|
| `V1__init_schema.sql` | users, user_auth_identities, refresh_tokens, audit_events |
| `V2__masters.sql` | master_profiles, master_services, master_schedules, master_portfolio_photos |
| `V3__bookings.sql` | bookings + GIST-индекс против двойного бронирования |
| `V4__telegram_chat.sql` | telegram_chat_id, telegram_link_tokens |
| `V5__analytics.sql` | analytics_events |
| `V6__user_name.sql` | users.name |
| `V7__cancellation_policy.sql` | cancellation policy, late cancellation tracking |
| `V8__auth_otp_and_telegram_login.sql` | otp_codes, telegram_login_sessions |
| `V9__reviews.sql` | reviews |
| `V10__payments.sql` | payments |
| `V11__master_timezone.sql` | master_profiles.timezone |
| `V12__outbox_events.sql` | outbox_events (transactional outbox) |
| `V13__performance_indexes.sql` | B-tree индексы для hot queries |
| `V14__platform_fee.sql` | platform_fee_percent, earnings |
| `V15__subscriptions.sql` | subscription_plans, subscriptions |
| `V16__salons.sql` | salons, master_profiles.salon_id |
| `V17__search_discovery.sql` | pg_trgm + GIN индексы, is_featured |
| `V18__master_slug.sql` | Vanity URL slug для мастеров |
| `V19__daily_stats.sql` | daily_stats агрегация |
| `V20__hourly_booking_stats.sql` | hourly_booking_stats |
| `V21__auto_noshow.sql` | auto_noshow_at, auto no-show |
| `V22__dual_bot.sql` | account_context, dual Telegram bots |
| `V23__otp_account_context.sql` | OTP + AccountContext |
| `V24__telegram_login_account_context.sql` | Telegram login + AccountContext |
| `V25__subscription_auto_confirm.sql` | auto_confirm для подписок |
| `V26__master_pro_bot.sql` | PRO bot token поля |
| `V27__tma_replay.sql` | TMA replay protection |
| `V28__turnstile.sql` | Cloudflare Turnstile |
| `V29__user_deletion.sql` | Account deletion (GDPR), PENDING_DELETION status |

---

## Ключевые фичи

- **Virtual threads** (Project Loom) — `spring.threads.virtual.enabled: true`
- **Transactional outbox** — надёжная доставка событий (уведомления, domain events)
- **Domain events** — типизированные события с handler registry
- **Full-text search** — pg_trgm + ILIKE fuzzy search с сортировкой (rating/popular/newest)
- **Rate limiting** — Bucket4j по IP (OTP, verify, auth, default)
- **Refresh token rotation** — reuse detection через Redis
- **Device binding** — deviceId привязка refresh token
- **OWASP dependency check** — в CI
- **Observability** — Prometheus metrics, structured JSON logging, correlation ID, Sentry
- **Parallel accounts** — один телефон/email -> CLIENT + MASTER (AccountContext)
- **Dual Telegram bots** — @QleexBot (client) + @QleexProBot (master)
- **Telegram Mini App** — auth via `initData`, replay protection, feature flag
- **Account deletion** — 2-phase GDPR (30-day grace period, PII cleanup, S3 cleanup)
- **Vanity URLs** — `/by-slug/{slug}` для мастеров
- **Subscriptions** — FREE / PREMIUM с auto-confirm
- **Payments** — YooKassa (prod) / stub (dev)
- **Salons** — создание, управление мастерами
- **Reviews** — отзывы с рейтингом
- **Cloudflare Turnstile** — CAPTCHA для auth endpoints

---

## Telegram Bot

- **Long polling** — daemon thread, стартует при запуске
- **Уведомления**: новая запись (мастеру), подтверждение/отмена (клиенту/мастеру), напоминания (24ч и 1ч)
- **Deep-link auth**: `/start login_<token>` → OTP в чат
- **Link account**: `/start link_<token>` → привязка Telegram к аккаунту
- **Auto no-show**: автоматическая отметка неявки
- Если `TELEGRAM_BOT_TOKEN` не задан — polling отключается

---

## OpenAPI / Swagger UI

| URL | Описание |
|---|---|
| `http://localhost:8080/swagger-ui.html` | Интерактивная документация |
| `http://localhost:8080/v3/api-docs` | JSON-схема для генерации клиентов |

---

## Тесты

- **590 unit тестов** (Mockito + MockMvc)
- **29 integration тестов** (Testcontainers: PostgreSQL 18 + Redis 7)
- CI: GitHub Actions (JDK 23, PostgreSQL 18, Redis 7)
- OWASP dependency check + Dependabot
