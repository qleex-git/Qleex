# Changelog

All notable changes to the Qleex backend are documented in this file.

Format based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
versioning follows [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

---

## [Unreleased]

_No unreleased changes._

---

## [1.6.0] - 2026-06-25

Consolidated June release (release-please CI was down since May — this is a manual cut).
Highlights below; full detail in the git log `v1.5.0..v1.6.0`. Migrations V48 → V67.

### Features

- **Master finance module** — P&L report (income + retail − COGS − expenses), operations
  journal («касса»), salon payroll (per-staff statements), MoM deltas, individual-master
  occupancy KPI, monthly net-profit trend.
- **Inventory / stock ledger** — per-service BOM → auto-COGS → true margin, weighted-average
  receive, suppliers + purchase history, low-stock inbox alerts.
- **Off-platform calendar (free CRM)** — phone-stub clients, CSV/vCard/xlsx import + undo,
  master-side recurring & multi-day bookings, waitlist queue + manual offer, CalDAV
  calendar-sync (152-ФЗ PII policy), registration-time stub claim («Вы [имя]?»).
- **Moderation** — `unblock` a BLOCKED master profile (BLOCKED → APPROVED); pre-publish review
  moderation flag; public platform-wide testimonial showcase endpoint.
- Tax piggy-bank calculator; AI-content studio (template provider behind an LLM seam); manual
  cash abonement issue; deposit-by-risk engine (charge gated by the payments flag);
  FULLY_BOOKED day-state + per-master daily booking cap; recurring weekly breaks.
- **Versioned credential encryption** — rotatable keys for calendar-sync + payouts.

### Bug Fixes

- **Sessions** — dedupe «Активные сессии» to one row per device (was growing on every login).
- **Reminders** — isolate per-booking failures in the 24h batch (one failure no longer starves
  the rest of the batch).
- **Outbox handlers** — take entity ids from the payload, not the outbox-event UUID (fixed
  inventory deduction + inbox deep-links being prod no-ops).
- **Finance** — kill MATERIALS-vs-COGS double-count; clamp P&L period to ≤366d; payroll
  dup-statement / salary-cap / upsert-race fixes.
- Deposit risk re-evaluated on reschedule; `VersionedSecretCipher.decrypt` throws on malformed
  input; admin outbox-age surfaced as a first-class health indicator.

### Performance

- Partial index for the налог-копилка revenue SUM.

### Changed

- SMS disabled entirely — email-only auth for now.

---

## [1.5.0] - 2026-05-05

Pre-launch infrastructure hardening + audit closure + payments-flag centralization.

### Added

- **PaymentsFeatureFlag + @OnPaymentsEnabled** ([5480015]) — central abstraction for `app.payments.enabled` gating. Replaces 13 scattered `if (paymentFlowProperties.enabled) throw ...` and `@Component @ConditionalOnProperty(...)` pairs.
  - `paymentsFlag.require(reason?)` для controller / service mutator gates
  - `paymentsFlag.isEnabled` для conditional branching (BookingService, RescheduleCommandService)
  - `@OnPaymentsEnabled` meta-annotation для bean-уровня (HoldExpiry, CreatePaymentRetry, Reconcile, RefundReconcile schedulers)
  - **Default flipped** `PaymentFlowProperties.enabled = false` (matches `application.yml: ${PAYMENTS_ENABLED:false}`)
  - 5 retention schedulers (Binding/DeviceTrust/Reconfirm/Package/GiftCard expiration) **explicitly NOT gated** — run regardless of flag, иначе legacy TTL-rows zombie
- **Release-please automation** ([941c129] / [02a4cff]) — googleapis/release-please-action@v4 на push to master, CHANGELOG generation, version bump в build.gradle.kts через `// x-release-please-version` marker, annotated git tags + GitHub Releases. Auth через "Qleex Release Bot" GitHub App (enterprise GHAS-locked GITHUB_TOKEN bypassed via App installation token).
- **W6 IaC** — OpenTofu + Yandex Cloud provider, modules: vpc, vm, pg, redis, s3, lockbox, dns, staging composition. Terraform Plan (PR) + Apply (manual approval) workflows.
- **W8 Resilience4j** — circuit breaker / retry / timeout на всех external integrations (T-Bank, S3, Telegram, SMS.ru, TG Gateway, Sentry, DaData). Grafana dashboard + Prometheus alerts.
- **W9.5 Yandex CDN** — purge client + portfolio/lifecycle hooks
- **I20 Loki/Promtail/Grafana** — log aggregation stack + 4 LogQL alerts ([7c4feda])
- **I47 quarterly k6 load test** — cron workflow + on-demand drill mode ([60856fb])
- **I49 ADRs** ([349df00]) — 10 records covering core decisions (Spring 4 / Postgres 18 / JWT-refresh / Yandex / dual bots / payments flag / Long money / audit chain / scheduler executor / flag abstraction)
- **Pre-launch operator kit** ([5383329] + [9222fda]) — 11 incident response runbooks, 15 ops-checklists, 6 shell scripts, 5 nginx hardened snippets, 5 Upptime templates, 4 legal templates (152-ФЗ ст. 21)

### Changed

- **Premium master tier removed** ([166365e]) — `subscriptions/` package, `SubscriptionService`, `Subscription*` enums/DTO/Repository, `isPremiumMaster()` call sites, `MasterProfileDto.premium`, `SUBSCRIPTION_*` events. **V24 drops `subscriptions` table** + `idx_subscriptions_master_status` (CASCADE). Future paid plans modelled from scratch.
- **W3.9 architect refactor** — extract subpackages: `audit/chain/` ([4b2a16e]), `payments/fiscal/` ([041006d]), `retention/` ([eab74ee]); SchedulerRegistry + /actuator/schedulers ([5f27eec]); 33/33 schedulers через executor ([a745b8f]); stale feature-flag CI guard ([36e561d])
- **Money widening** — Int → BIGINT для всех money columns. V19/V20/V21 миграции ([cd2cf90]) + 6 remaining kopecks fields post-T-Bank-audit ([6860849])
- **OpenAPI regen** — Springdoc int → double formatting drift fix ([80f7ff2])

### Database

- **V25** — audit hash chain (tamper-evident)
- **V26** — monotonic seq_num + autovacuum tuning ([87fb7ed])
- **V27** — SQL audit fixes ([868fbbe], 17 findings)
- **V28** — remaining audit deferrals + RLS ([a7bd16f])
- **V29** — outbox dead-letter (retry_count, dead_lettered_at, partial index) — F74
- **V30** — drop dead `idx_audit_events_chain_head` (replaced by V26 seq_num seal)
- **V31** — notification_deliveries content columns (subject/html_body/plain_body/text_body) — F47 retry now replays persisted body
- **V32** — audit_events lookup indexes (action+created_at, entity_type+entity_id partial) — F17+F23

### Fixed (audit closures)

- **W11 (2026-05-02)** — full audit closure: 62 findings (1 CRIT / 21 HIGH / 22 MED / 8 LOW). Highlights: F1 XFF rightmost (anti-spoof), F9 (CRIT) AuditHashVerifier OOM cap + truncated metric, F47 NotificationDeliveryRetry now replays persisted body, F60 tbank.refunded backfill ledger Refund row, F77 avatarUrl 152-ФЗ erasure, F79 analytics retention 90d, F80 consent_audit retention 5y, F81 ImageProcessingHandler HEAD-check size, F45 Telegram rate-limiter (25/sec), F46 BotPollerLeaderElection (Redis SET-NX-EX 60s, fail-closed)
- **W12.A/E/B (2026-05-03)** — code-actionable items: F29 findByIdForUpdate, F43+F66 gift-card check rate limit, F48 Telegram HTML escape, F51 sendRawTelegram BotScope, F54 typed status, F70 PackageService.purchasePackage gated, F94 consent deviceId per-user sentinel
- **CI workflow hygiene** — Backend CI Semgrep upload `continue-on-error` ([7fe10e3]); CodeQL workflows на `workflow_dispatch:` only до GHAS enabled; OpenAPI Drift Check S3_CORS_ORIGINS env in workflow ([96dcfc9]); release-please tag-format pinned ([00cddca])
- **axios → 1.16.0** ([1499291]) — 13 GHSA Dependabot alerts (prototype pollution / no_proxy bypass / CRLF injection / DoS) — qleex-web side, mentioned for cross-repo context

---

## [1.4.0] - 2026-05-05

Anchor release. No code changes since 1.3.1 — versioned to mark "pre-offline-settlement" milestone in repo history. See git tag `v1.4.0` ([0ba0971]).

---

## [1.3.1] - 2026-04-14

### Added

- **PAYMENTS_ENABLED feature flag** — `app.payments.enabled` (default: `false`). When disabled, bookings are created without deposit/payment, tips are blocked, card binding is blocked. Earnings display unaffected. ([423341b])

### Fixed

- **Admin lifecycle actor** — `adminCompleteBooking` and `adminMarkNoShow` now use `TransitionActor.SYSTEM` instead of `MASTER`, matching `adminConfirmBooking`. ([930e7bb])
- **Salon master deactivation** — `deactivateMaster` now calls `save()` after setting `isActive = false`. ([930e7bb])
- **Salon client pagination** — in-memory segment filter no longer corrupts `PageImpl` total count. ([930e7bb])
- **Salon schedule clock** — `setVacation` and `setBuffer` reset branches use injected `Clock` instead of `Instant.now()`. ([930e7bb])
- **Salon public listing** — `listPublicSalons` cached with `@Cacheable("public-salons")` to mitigate full table scan. ([930e7bb])
- **Salon deletion guard** — `requestDeletion` now checks the owner's own master profile bookings in addition to salon master bookings. ([930e7bb])

---

## [1.3.0] - 2026-04-11

Salon platform v2 — full salon lifecycle, team management, centralized service catalog.

### Added

- **Salon service catalog** — centralized service management with `V12__salon_service_catalog.sql`, catalog UUID consistency across booking and scheduling ([a83f07b])
- **Salon lifecycle** — profile pause, 2-phase GDPR deletion, provenance cascade ([5021fab])
- **Live floor & team chat** — `arrivedAt` tracking, overrun detection, salon-scoped messaging ([a2f39d8])
- **Allocation engine** — slot scoring, recommendation sort, cross-master recovery ([26ece4a])
- **Client formulas** — smart labels (VIP, at-risk, birthday, high spender) with `V8__client_formula.sql` ([65061fb])
- **Salon booking flow** — service catalog, offerings, any-master slots ([fe45a88])
- **Salon analytics** — service breakdown, peak times, client mix, occupancy ([c874c00])
- **Salon CRM** — visit history, salon-scoped client list, staff attribution ([f25df29])
- **Salon master scheduling** — buffer, vacation, exceptions, time blocks, per-master stats ([194b6b8])
- **Salon dashboard stats** — aggregate KPIs, per-master breakdown, timelines ([e1fee50])
- **Salon calendar** — booking-to-salon-master linkage, grouped calendar API, assignment, slots ([1cac49c])
- **Profile type & virtual masters** — INDIVIDUAL/STAFF profile type, virtual masters CRUD ([111129d])
- **Smart issue routing** — salon alerts with severity and routing ([a592d74])
- **Chat read tracking** — vacation occupancy, salon health score ([0208113])
- **SEO sitemap data endpoints** ([287bd11])
- **Salon discovery** — public reviews aggregation ([e77ee75])
- **Admin salon management** — list, view, force-pause, force-delete ([997f502])
- **Support salon context** — detail view, read-only team chat ([db6cf99])
- **Salon booking creation** — BookingDto salon context, SalonDto reviews ([5a41c5d])
- **Test coverage** — 86 new tests: admin/salon/lifecycle (57 tests), untested controllers (29 tests) ([a6d6b76], [5f99050])

### Fixed

- Support audit — `assignTicket` transactional+audit, SQL whitelist, pagination validation ([02cebf9])
- Admin audit — JSON injection in audit log, N+1 in salon list ([44349dd])
- 14 backend bugs — pessimistic locks, race conditions, N+1, unsafe assertions ([b4bb1a2])
- ServiceId identity — use catalog UUID consistently, add `@Transactional` ([fdf4a78])
- Salon catalog migration NOT NULL crash, booking duration override, CHECK constraint ([8031d5a])
- Timezone validation, booking ref ownership, recovery auth order ([5a9aa4b])
- Bug audit — Clock injection, `@Transactional`, i18n, null safety ([0a77f72])
- MEDIUM bugs — timezone, N+1, completionRate, validation, export consistency ([d10ea66])
- Backend bug audit — ownership, clock, PII wipe, labels, service match ([e6f604a])

### Database

- `V3__staff_password.sql` — staff password hashing
- `V4__otp_email_staff.sql` — OTP for email, staff email field
- `V5__profile_type_and_salon_masters.sql` — profile type, salon master relationships
- `V6__booking_salon_master.sql` — booking salon_id/master_id foreign keys
- `V7__salon_master_scheduling.sql` — salon staff scheduling, team chat
- `V8__client_formula.sql` — client formula, intake forms
- `V9__live_flow_team_chat.sql` — live flow team chat reads tracking
- `V10__profile_salon_lifecycle.sql` — profile/salon lifecycle status
- `V11__team_chat_reads.sql` — team chat read receipts
- `V12__salon_service_catalog.sql` — centralized salon service catalog

---

## [1.2.0] - 2026-04-01

Staff auth, security audit fixes, demo seed data.

### Added

- **Staff email+password auth** — password hashing, security audit fixes (24 issues) ([0cb1a8d])
- **Master createdAt** — exposed in `MasterProfileSummaryDto` for NEW badge ([fdbe8e2])
- **Test accounts** — fixed OTP for local development ([36795ba])
- **Demo seed** — demo masters SQL for local env ([b0ceee3])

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

[Unreleased]: https://github.com/qleex-git/Qleex/compare/v1.5.0...HEAD
[1.5.0]: https://github.com/qleex-git/Qleex/compare/v1.4.0...v1.5.0
[1.4.0]: https://github.com/qleex-git/Qleex/compare/v1.3.1...v1.4.0
[1.3.1]: https://github.com/qleex-git/Qleex/compare/v1.3.0...v1.3.1
[1.3.0]: https://github.com/qleex-git/Qleex/compare/v1.2.0...v1.3.0
[1.2.0]: https://github.com/qleex-git/Qleex/compare/v1.1.0...v1.2.0
[1.1.0]: https://github.com/qleex-git/Qleex/compare/v1.0.0...v1.1.0
[1.0.0]: https://github.com/qleex-git/Qleex/compare/v0.1.0...v1.0.0
[0.1.0]: https://github.com/qleex-git/Qleex/releases/tag/v0.1.0
