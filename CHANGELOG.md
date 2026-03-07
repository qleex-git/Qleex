# Changelog

All notable changes to the Qleex backend are documented in this file.

Format based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### Added
- Load tests (k6): 5 scenarios, Grafana dashboard, baseline docs
- `setChatMenuButton` on `/start` for both Telegram bots
- Account deletion (2-phase GDPR): request, 30-day grace period, finalize
- Vanity URLs for master profiles (`/by-slug/{slug}`)
- Admin portfolio endpoint (`GET /admin/portfolio`)

### Fixed
- Paginated support/admin user queries (N+1)
- `SmtpEmailSender` profile: AND expression to exclude test & e2e
- `ValidPublicUrl` hardening: strict allowlist, IDN normalization, IP literal ban

### Security
- LogSanitizer + MDC policy
- Dependabot enabled

## [0.1.0] - 2026-02-01

### Added
- Phone OTP auth (request + verify)
- Email OTP auth (request + verify)
- Telegram Mini App auth (HMAC-SHA256)
- Telegram Deep-Link auth (OTP via bot)
- Google/Apple OAuth (off by default)
- JWT access + refresh token rotation with device binding
- Parallel accounts: one phone -> CLIENT + MASTER (AccountContext)
- Dual Telegram bots: @QleexBot (client) + @QleexProBot (master)
- Master profiles, services, schedule, portfolio (S3/MinIO)
- Booking system with slot calculation, GIST exclusion constraint
- Booking lifecycle: PENDING -> CONFIRMED -> COMPLETED / NO_SHOW / CANCELLED
- Reviews with rating aggregation
- Payments (YooKassa prod / stub dev)
- Subscriptions (FREE / PREMIUM) with auto-confirm
- Salons (create, manage masters)
- Platform fee and earnings
- Full-text search (pg_trgm + GIN, fuzzy `?q=`)
- Telegram bot: notifications, reminders (24h + 1h), auto no-show
- Transactional outbox + domain events
- Analytics: overview, bookings, users, masters, services, funnel, realtime
- Audit log (append-only)
- Admin panel: stats, user management, role/status changes, featured masters
- Support panel: read-only bookings and users
- Rate limiting (Bucket4j by IP)
- Cloudflare Turnstile CAPTCHA support
- Redis caching with ResilientCacheErrorHandler
- Prometheus metrics, structured JSON logging, correlation ID, Sentry
- OpenAPI / Swagger UI (springdoc 3.0.1)
- Flyway migrations V1-V29
- 590 unit + 29 integration tests (Testcontainers)
- CI: GitHub Actions (JDK 23, PostgreSQL 18, Redis 7)
- Docker Compose (dev + prod + monitoring profiles)
- OWASP dependency check in CI
