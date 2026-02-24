# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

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
./gradlew test --tests "com.qlee.auth.AuthServiceTest"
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

## Архитектура

**Qlee** — Kotlin + Spring Boot 4 backend для платформы мгновенной записи к бьюти-мастерам. API-first: один backend обслуживает Telegram Mini App (MVP), Web, Android, iOS, Admin и Support.

### Структура пакетов (`com.qlee`)

| Пакет | Содержимое |
|---|---|
| `common/response` | `ApiResponse<T>` — единая обёртка всех ответов `{ success, data?, message?, error? }` |
| `common/exception` | `GlobalExceptionHandler`, `NotFoundException` (404), `BusinessRuleException` (409) |
| `security/` | `JwtService`, `JwtAuthFilter`, `SecurityConfig` — stateless JWT-пайплайн |
| `auth/` | OTP-флоу + Telegram initData auth: `AuthController`, `AuthService`, `OtpService`, `TelegramAuthService` |
| `users/` | `User`, `UserAuthIdentity`, `RefreshToken`, `TelegramLinkToken`, enum-ы, репозитории, `WhoamiController` |
| `masters/` | Профили мастеров, услуги, расписание, портфолио: `MasterProfileService`, `MasterController` |
| `bookings/` | Бронирования, статусы, слоты: `BookingService`, `BookingController` |
| `bot/` | Telegram Bot: `TelegramBotClient`, `NotificationService`, `TelegramUpdatePoller`, `TelegramUpdateHandler`, `ReminderScheduler` |
| `audit/` | `AuditEvent`, `AuditRepository`, `AuditService` — append-only лог действий |
| `admin/` | `AdminController` — ADMIN-only эндпоинты |
| `support/` | `SupportController` — SUPPORT/ADMIN эндпоинты |

### Auth-флоу

**Phone OTP:**
1. `POST /api/v1/auth/otp/request` — отправить OTP (MVP: заглушка, код всегда `"0000"`)
2. `POST /api/v1/auth/otp/verify` — верифицировать OTP → при первом входе автосоздаётся `CLIENT` → возвращаются токены

**Telegram Mini App:**
1. `POST /api/v1/auth/telegram` — принимает `initData` из `Telegram.WebApp.initData`, проверяет HMAC-SHA256 подпись с bot token → выдаёт токены

**Общее:**
- `POST /api/v1/auth/refresh` — ротация refresh-токена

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
- **`/start`** — автоматически привязывает `telegram_chat_id` к пользователю если он входил через Telegram; для phone-auth пользователей — через deeplink-токен `/start link_<token>`
- **Уведомления** (`NotificationService`):
  - Мастеру: новая запись
  - Клиенту: запись подтверждена / отменена мастером
  - Мастеру: запись отменена клиентом
  - Обоим: напоминание за 24ч и за 1ч до записи
- **Reminders** (`ReminderScheduler`, `@Scheduled`): каждые 5 мин (24ч окно) и каждую минуту (1ч окно); идемпотентно через `reminder_24h_sent_at` / `reminder_1h_sent_at`
- Если `TELEGRAM_BOT_TOKEN` не задан — polling отключается автоматически

### База данных

Миграции Flyway в `src/main/resources/db/migration/`, формат `V{n}__{описание}.sql`.

| Миграция | Содержимое |
|---|---|
| `V1__init_schema.sql` | `users`, `user_auth_identities`, `refresh_tokens`, `audit_events` |
| `V2__masters.sql` | `master_profiles`, `master_services`, `master_schedules`, `master_portfolio_photos` |
| `V3__bookings.sql` | `bookings` + `EXCLUDE USING GIST` (btree_gist) против двойной записи |
| `V4__telegram_chat.sql` | `users.telegram_chat_id`, `telegram_link_tokens` |

Enum-ы хранятся как `TEXT` с `CHECK`-ограничениями — совместимо с `@Enumerated(EnumType.STRING)`.

Двойная запись предотвращается на уровне БД: `EXCLUDE USING GIST (master_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&) WHERE status != 'CANCELLED'`.

Для локальной разработки — Docker Compose поднимает PostgreSQL 18 на порту **5433**, credentials: `qlee/qlee/qlee`.

### Переменные окружения

| Переменная | Описание |
|---|---|
| `DATABASE_URL` | JDBC URL (дефолт: `jdbc:postgresql://localhost:5433/qlee`) |
| `DATABASE_USERNAME` | Пользователь БД |
| `DATABASE_PASSWORD` | Пароль БД |
| `JWT_SECRET` | Секрет для подписи JWT (мин. 32 символа) |
| `TELEGRAM_BOT_TOKEN` | Токен бота (валидация initData + отправка уведомлений) |

### OpenAPI / Swagger

- Зависимость: `springdoc-openapi-starter-webmvc-ui:3.0.1` (версия для Spring Boot 4)
- Swagger UI: `http://localhost:8080/swagger-ui.html`
- JSON-схема: `http://localhost:8080/v3/api-docs`
- CORS разрешён для: `localhost:3000`, `*.vercel.app`, `qlee.app`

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
- **Фронтенд**: `qlee-web` — отдельный репозиторий Next.js, ожидает поля `title`, `price`, `schedule`, `active`.
