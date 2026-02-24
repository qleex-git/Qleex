# Qlee Backend

Kotlin + Spring Boot 4 backend для платформы записи к бьюти-мастерам.
Обслуживает Telegram Mini App, Web, Android, iOS, Admin и Support.

---

## Стек

| Компонент | Версия |
|---|---|
| Kotlin | 2.1.10 |
| Spring Boot | 4.0.3 |
| PostgreSQL | 18 |
| Flyway | 12.x |
| jjwt | 0.12.6 |

---

## Быстрый старт

### 1. Требования

- JDK 23+
- Docker + Docker Compose
- (опционально) Telegram Bot Token

### 2. Запуск базы данных

```bash
docker-compose up -d
```

PostgreSQL поднимается на `localhost:5433`, база `qlee`, пользователь `qlee`, пароль `qlee`.

### 3. Запуск приложения

```bash
./gradlew bootRun
```

Приложение стартует на `http://localhost:8080`.
Flyway автоматически применяет миграции V1–V4 при старте.

### 4. Сборка

```bash
./gradlew build
```

---

## Переменные окружения

| Переменная | По умолчанию | Описание |
|---|---|---|
| `DATABASE_URL` | `jdbc:postgresql://localhost:5433/qlee` | JDBC URL |
| `DATABASE_USERNAME` | `qlee` | Пользователь БД |
| `DATABASE_PASSWORD` | `qlee` | Пароль БД |
| `JWT_SECRET` | (встроенный дев-секрет) | Секрет для подписи JWT, минимум 32 символа |
| `TELEGRAM_BOT_TOKEN` | — | Токен бота (для auth + уведомлений) |
| `TELEGRAM_MINI_APP_URL` | — | URL Mini App вида `https://t.me/<bot>/<app>` |

---

## OpenAPI / Swagger UI

Доступен при запущенном приложении:

| URL | Описание |
|---|---|
| `http://localhost:8080/swagger-ui.html` | Интерактивная документация |
| `http://localhost:8080/v3/api-docs` | JSON-схема для генерации клиентов |

Фронтенд генерирует TypeScript-типы: `npm run gen:api` в репозитории `qlee-web`.

---

## API

### Публичные (без токена)

```
POST /api/v1/auth/otp/request          # Запросить OTP на телефон
POST /api/v1/auth/otp/verify           # Подтвердить OTP → получить токены
POST /api/v1/auth/telegram             # Войти через Telegram Mini App (initData)
POST /api/v1/auth/refresh              # Обновить access token

GET  /api/v1/public/masters            # Список мастеров (?city=)
GET  /api/v1/public/masters/{id}       # Профиль мастера
GET  /api/v1/public/masters/{id}/slots # Свободные слоты (?date=&serviceId=)
```

### Для авторизованных (Bearer токен)

```
GET    /api/v1/app/masters/me                    # Мой профиль мастера
POST   /api/v1/app/masters/me                    # Создать профиль мастера
PUT    /api/v1/app/masters/me                    # Обновить профиль
POST   /api/v1/app/masters/me/services           # Добавить услугу
PUT    /api/v1/app/masters/me/services/{id}      # Обновить услугу
DELETE /api/v1/app/masters/me/services/{id}      # Удалить услугу
PUT    /api/v1/app/masters/me/schedule           # Обновить расписание
POST   /api/v1/app/masters/me/portfolio          # Добавить фото
DELETE /api/v1/app/masters/me/portfolio/{id}     # Удалить фото

POST   /api/v1/app/bookings                      # Создать запись
GET    /api/v1/app/bookings                      # Мои записи
GET    /api/v1/app/bookings/{id}                 # Запись по ID
DELETE /api/v1/app/bookings/{id}                 # Отменить (клиент)
POST   /api/v1/app/bookings/{id}/confirm         # Подтвердить (мастер)
POST   /api/v1/app/bookings/{id}/cancel          # Отменить (мастер)
POST   /api/v1/app/bookings/{id}/complete        # Завершить (мастер)
POST   /api/v1/app/bookings/{id}/no-show         # Клиент не пришёл (мастер)
```

---

## Структура пакетов

```
com/qlee/
├── auth/          — OTP и Telegram Mini App авторизация
├── users/         — User, RefreshToken, TelegramLinkToken, WhoamiController
├── masters/       — Профили, услуги, расписание, портфолио мастеров
├── bookings/      — Записи, статусы, слоты
├── bot/           — Telegram Bot: long polling, уведомления, напоминания
├── security/      — JWT фильтр и конфигурация Spring Security
├── audit/         — Append-only лог действий
├── admin/         — ADMIN эндпоинты
├── support/       — SUPPORT/ADMIN эндпоинты
└── common/        — ApiResponse, GlobalExceptionHandler
```

---

## Миграции БД

| Файл | Содержимое |
|---|---|
| `V1__init_schema.sql` | users, user_auth_identities, refresh_tokens |
| `V2__masters.sql` | master_profiles, master_services, master_schedules, master_portfolio_photos |
| `V3__bookings.sql` | bookings с GIST-индексом против двойного бронирования |
| `V4__telegram_chat.sql` | telegram_chat_id в users, telegram_link_tokens |

---

## Соглашения по API

| Аспект | Правило |
|---|---|
| Цены | В БД — копейки (`price_kopecks`), в API — рубли (`price: Int`) |
| Услуги | Entity: поле `name`; DTO/API: поле `title` |
| Сводка мастера | Возвращает `services[]` + `bio` (не `serviceCount`) |
| Расписание | Поле `schedule` (не `schedules`) |
| Статусы | `PENDING → CONFIRMED → COMPLETED / NO_SHOW`, `PENDING/CONFIRMED → CANCELLED` |

---

## Telegram Bot

При нажатии `/start` бот отправляет кнопку "Открыть Qlee" (если задан `TELEGRAM_MINI_APP_URL`).
Пользователь открывает Mini App → фронтенд получает `initData` → отправляет на `POST /api/v1/auth/telegram` → пользователь залогинен.

Уведомления отправляются автоматически при:
- создании записи (мастеру)
- подтверждении записи (клиенту)
- отмене записи (второй стороне)
- за 24 часа и за 1 час до записи (обоим)
