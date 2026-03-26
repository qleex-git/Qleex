# Changelog

All notable changes to the Qleex backend are documented in this file.

Format based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
versioning follows [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

---

## [Unreleased]

_No unreleased changes._

---

## [1.1.0] - 2026-03-27

### Added

- **User avatars** — `avatarUrl` field on `User` entity, exposed in `UserDto`, `BookingClientDto`, and `MasterClientDto`. Clients and masters can set their avatar via `PUT /app/me`. ([daa42ce], [bfa7694])
- **Booking status filter** — `GET /app/bookings?status=CONFIRMED` filters bookings by status for both clients and masters. ([a5775f8])
- **Embedded reviews in bookings** — `BookingDto` now includes the associated `ReviewDto` inline, eliminating separate API calls. ([dea1b89])
- **Embedded receipts in bookings** — `BookingDto` includes `receiptUrl` for completed payments, Yandex Go-style payment check UX. ([7dd878f])

### Changed

- CRM client list queries (`MasterClientProjection`) now SELECT and GROUP BY `avatar_url` for display in master's client cards.

### Database

- `V2__user_avatar.sql` — adds `avatar_url TEXT` column to `users` table.

### Migration Guide

No breaking changes. New `avatarUrl` fields are nullable and default to `null`. Existing API consumers are unaffected.

---

## [1.0.0] - 2026-03-26

First production-ready release. Complete backend for the Qleex instant beauty booking platform — a single API serving Telegram Mini App, Web, Android, iOS, Admin, and Support clients.

### Highlights

- **220+ commits** since initial prototype
- **1670+ tests** (unit + integration), 0 failures
- **82 database migrations** (squashed to V1 for clean production start)
- **5 auth methods** — Phone OTP, Email OTP, Telegram Mini App, Telegram Deep-Link, Google/Apple OAuth
- **Full payment lifecycle** — T-Bank two-stage holds, autopay, payouts, promo codes
- **Observability platform** — 7-phase rollout with alerting, SLA tracking, and self-serve analytics

### Auth & Identity

- Phone OTP auth — 6-digit code via SMS, SHA-256 hashed, rate-limited (3 req / 10 min)
- Email OTP auth — same flow via SMTP
- Telegram Mini App auth — HMAC-SHA256 initData verification with replay protection
- Telegram Deep-Link auth — session token + OTP via bot chat
- Google/Apple OAuth — JWKS ID token verification (off by default, feature-flagged)
- JWT access tokens (15 min) + refresh token rotation (30 days) with device binding
- Parallel accounts — one phone number creates both CLIENT and MASTER identities (`AccountContext`)
- Dual Telegram bots — `@QleexBot` (client) and `@QleexProBot` (master) with context-aware auth
- Account deletion — 2-phase GDPR: 24h cooldown, 30-day grace period, PII wipe via cron
- GDPR data export — full personal data in JSON+ZIP (`T1-6`)
- Personal data consent — processing control layer with analytics enforcement

### Booking Engine

- Slot calculation — 15-min stepping with buffer gaps, vacation/exception/weekly priority
- Double-booking prevention — PostgreSQL `EXCLUDE USING GIST` with `btree_gist`
- Booking lifecycle — `PENDING → CONFIRMED → CLIENT_ARRIVED → COMPLETED / NO_SHOW / CANCELLED`
- Reschedule — atomic cancel+validate+create, max 2 per chain
- Multi-service booking — line items, bundle price resolver, combined slot validation
- Recurring bookings — series generation, auto-scheduling via cron
- No-show blocking — clients with 3+ no-shows in 30 days auto-blocked
- Abandoned booking recovery — intent tracking with multi-channel recovery notifications
- Safety nets — race condition → 409, graceful service delete, vacation auto-cancel

### Payments

- **T-Bank acquiring** — two-stage authorization (hold → capture), 7-day hold expiry
- Payment modes — `FULL_CARD`, `DEPOSIT_PLUS_CASH` with `CLIENT_ARRIVED` status trigger
- Saved payment methods — CIT autopay with device trust scoring
- Platform fee — configurable commission with earnings calculation
- Master payouts — payout lifecycle with admin management
- Promo codes — validation, booking integration, admin CRUD
- Tips — 50–10,000₽, 30-day window post-completion, anonymous notifications
- Circuit breaker — T-Bank resilience with exception classification
- Gift cards and service packages — funding resolver for booking payments

### Master Tools

- Profile management — services, schedule, portfolio (S3/MinIO), vanity URLs (`/by-slug/{slug}`)
- Service categories — filterable enum with admin backfill tooling
- Service variants — price tiers with cross-master slot aggregation
- Schedule exceptions — day off / custom hours, max 365, past-date rejection
- Buffer between appointments — 0–120 min configurable gap
- Vacation mode — date range with affected bookings count
- Daily tools — time blocks, reschedule suggestions, morning summary
- Earnings dashboard — daily chart, CSV export, average check, deposit tracking
- Self-serve analytics — per-master revenue, clients, bookings, services
- Profile completeness — computed score with actionable hints

### CRM & Client Management

- Client notes, alerts, and tags (Phase 1)
- Segments, internal rating, predictions, reminder enrichment (Phase 2)
- Visit photos, aftercare guidance, birthday greetings, client export (Phase 3)
- Client reputation — trust/risk signals, `BookingClientDto` with `riskLevel`, `actionHint`
- Favorites — CRUD, enriched list, viewer-context endpoint, popular badge, weighted search

### Reviews

- Rating aggregation with configurable review window
- Master reply to reviews
- Review editing and moderation (admin)
- Paginated review queries
- Review photos (rich content)

### Notifications & Messaging

- Telegram bot — long polling, booking confirmations, cancellations, reminders (24h + 1h)
- In-app notification inbox — event-driven, deduplication, unread count
- Email/SMS booking notifications with delivery tracking
- Deep linking in all notification channels
- Push platform foundation — Web Push, transport abstraction, delivery orchestration
- Per-booking chat — thread abstraction, cursor-based messages, lifecycle policy
- Smart rebooking reminders — eligibility pipeline, multi-channel dispatch
- Waitlist — slot matching engine, offer lifecycle, multi-channel notifications
- Context-aware notification copy — payment details, status badges

### Search & Discovery

- Full-text search — `pg_trgm` + GIN indexes, fuzzy `?q=` with `LEFT JOIN LATERAL`
- Catalog filters — price range, rating, available today, service category
- Geo-search — PostGIS proximity filter, distance badge, nearby toggle
- Next available slot — shared `SlotEngine`, batch enrichment, public endpoint
- Sorting — `MasterSort` enum (relevance, distance, rating, price)

### Admin & Support

- Admin panel — stats, user management, role/status changes, featured masters
- Admin booking management — cancel, confirm, complete, no-show
- Admin bootstrap seeder — transactional convergence on startup
- Support ticket system — conversations, rate limits, internal notes, SLA tracking
- Support panel — read-only bookings and users with pagination
- RBAC — fine-grained permissions for all staff endpoints

### Subscriptions & Salons

- Subscriptions — FREE / PREMIUM with auto-confirm for premium masters
- Salons — CRUD, master invite/remove, salon-scoped filtering

### Observability

- Prometheus metrics + Grafana dashboards
- Structured JSON logging with correlation ID
- Sentry error tracking
- Analytics platform — overview, bookings, users, masters, services, funnel, realtime
- Alert state machine — configurable thresholds, admin notification
- Support lifecycle analytics — assignment, SLA metrics
- Event versioning and quality/readiness endpoint
- `ScheduledJobExecutor` — all 31 scheduler jobs migrated with runtime observability

### Infrastructure

- Docker Compose — dev, prod, monitoring profiles
- Nginx reverse proxy configuration
- CI/CD — GitHub Actions (JDK 23, PostgreSQL 18, Redis 7)
- OWASP dependency check (weekly)
- Dependabot with auto-merge for patch updates
- Load tests — k6 (5 scenarios), baseline documentation
- Testcontainers for integration tests
- OpenAPI / Swagger UI (`springdoc 3.0.1`)
- Redis caching with `ResilientCacheErrorHandler`
- Rate limiting — Bucket4j per IP with category taxonomy
- Transactional outbox + typed domain events with handler registry
- Media upload — S3 presigned URLs, image processing, magic bytes validation

### Security

- Cloudflare Turnstile CAPTCHA
- `ValidPublicUrl` — strict allowlist, IDN normalization, IP literal ban
- JWT startup guard + OTP constant-time comparison
- `LogSanitizer` + MDC policy — no PII in logs
- `X-Request-Id` sanitization
- CORS — config-driven origins with fail-fast validation
- Security headers, CSRF protection, device binding, reuse detection
- Gitleaks secret scanning in CI
- Per-user upload rate limit
- Webhook anti-flood protection

### Architecture

- Package-by-feature with ArchUnit boundary enforcement
- Command/query separation in admin and booking services
- `BookingService` decomposition — 1437 → 313 lines, 6 extracted services
- Canonical policies — `WaitlistLifecyclePolicy`, `RecurringGenerationPolicy`
- `SlotAvailabilityService` — single source of truth for slot calculation
- `DayAvailabilityResolver` — vacation > exception > weekly schedule priority
- `@Validated` on all 21 `ConfigurationProperties` with domain constraints
- KDoc contracts on service boundaries
- Query count regression harness

### Database

- 82 migrations squashed to single `V1__init.sql` for clean production start
- PostgreSQL 18 with `btree_gist`, `pg_trgm`, PostGIS extensions
- Enum storage as `TEXT` with `CHECK` constraints
- Prices stored in kopecks (`INT`), converted in DTO layer

---

## [0.1.0] - 2026-02-01

Initial working prototype.

### Added

- Phone OTP auth (request + verify)
- Email OTP auth (request + verify)
- Telegram Mini App auth (HMAC-SHA256)
- Telegram Deep-Link auth (OTP via bot)
- Google/Apple OAuth (off by default)
- JWT access + refresh token rotation with device binding
- Master profiles, services, schedule, portfolio (S3/MinIO)
- Booking system with slot calculation, GIST exclusion constraint
- Booking lifecycle: PENDING → CONFIRMED → COMPLETED / NO_SHOW / CANCELLED
- Reviews with rating aggregation
- Payments (T-Bank prod / stub dev)
- Subscriptions (FREE / PREMIUM) with auto-confirm
- Salons (create, manage masters)
- Platform fee and earnings
- Full-text search (pg_trgm + GIN, fuzzy `?q=`)
- Telegram bot: notifications, reminders (24h + 1h), auto no-show
- Transactional outbox + domain events
- Audit log (append-only)
- Admin panel: stats, user management, role/status changes, featured masters
- Support panel: read-only bookings and users
- Rate limiting (Bucket4j by IP)
- Prometheus metrics, structured JSON logging, correlation ID, Sentry
- OpenAPI / Swagger UI (springdoc 3.0.1)
- Flyway migrations V1–V29
- 590 unit + 29 integration tests (Testcontainers)
- CI: GitHub Actions (JDK 23, PostgreSQL 18, Redis 7)
- Docker Compose (dev + prod + monitoring profiles)
- OWASP dependency check in CI

---

[Unreleased]: https://github.com/qleex-git/Qleex/compare/v1.1.0...HEAD
[1.1.0]: https://github.com/qleex-git/Qleex/compare/v1.0.0...v1.1.0
[1.0.0]: https://github.com/qleex-git/Qleex/compare/v0.1.0...v1.0.0
[0.1.0]: https://github.com/qleex-git/Qleex/releases/tag/v0.1.0
