# Email system — comprehensive plan (production-grade, 2026)

> **Status update 2026-05-24 (commit `0627f28`):** Section 2 "wire 8 dead
> templates" is **CLOSED**. The 6 dead-since-launch send paths
> (ticket-assigned/new-urgent/customer-replied-support, refund-failed-support,
> payout-batch-complete-admin, security-incident-admin) are wired via 3 new
> notifier services (`RefundFailureNotifier`, `PayoutBatchNotifier`,
> `SecurityIncidentNotifier`) plus inline `SupportTicketService` calls. The
> earlier `new-device-login` + `email-change-verify` family wirings stayed.
> ButtonV2 inline-href bug fixed (every RX CTA was rendering literal
> `[[${ctaUrl}]]`); ModerationStatus gained PENDING; digest schedulers run
> on real counts (not `0L` stubs). 5210 tests green. See
> [[email-templates-todo]] memory for the closed rollup, [[audit-closure-2026-05-24]]
> for the full diff inventory.

## Context

After I52 Postbox close-out (`4b87ef3` 2026-05-13) the email plumbing is mostly working: render pipeline, provider, webhook ingest, suppression list, unsubscribe, dedup, consent gates. **13/21 templates were wired at that point; the remaining 8 dead paths closed in 0627f28 (2026-05-24).** Several `DomainEventType` values still lack templates, and the user-management surface for email is **completely missing**. Phone-OTP users — the post-Phase-1 majority — have no email at all and silently miss booking confirmations, reminders, 54-ФЗ receipts, and security alerts.

This document is the **single source of truth** for everything email-related Qleex must still build to reach feature parity with top-tier transactional programs (Booking.com, Fresha, Yandex Eda, Tinkoff) **with production-grade rollout discipline**. The plan integrates the review-pass that surfaced 90+ production gaps + RU-market constraints + safe-rollout principles. Sections 1–16 are the WHAT. Sections 17–22 are the HOW (rollout, observability, acceptance, guardrails, open questions, ownership).

**Legal context (verified 2026-05-13 against Google bulk-sender docs):** Gmail Feb 2024 bulk-sender requirements made permanent Nov 2025 — DMARC, SPF, DKIM, RFC 8058 one-click POST, spam rate <0.30 %, RFC 5322 compliance, valid PTR, TLS. Yahoo + Microsoft align. Russian law constraints: 54-ФЗ ст.1.2 п.5 (fiscal receipt delivery), 152-ФЗ ст.10/14/21 (purpose, export, erasure notification), 38-ФЗ ст.18 (marketing consent).

---

## Section 1 — Email management (add / change / revert)

The most user-visible gap. Build first; everything else builds on it.

### 1.1 Endpoints

| Method | Path | Auth gate | Rate limit | Purpose |
|---|---|---|---|---|
| `POST` | `/api/v1/app/me/email/add` | any auth'd user | 3/10min per user-id **and** per src-IP | request OTP to new address |
| `POST` | `/api/v1/app/me/email/verify-add` | any auth'd user | 5 attempts/code | submit OTP → create EMAIL identity |
| `POST` | `/api/v1/app/me/email/change-request` | recent-auth (§1.5) | 3/10min per user-id **and** per src-IP | start change of existing email |
| `POST` | `/api/v1/app/me/email/change-confirm` | recent-auth | 5 attempts/code | submit OTP → swap identity |
| `GET ` | `/api/v1/public/email/revert?token=...` | revert-token (HMAC) | 5 attempts/token | render confirm-page only — **no execute** |
| `POST` | `/api/v1/public/email/revert` | revert-token + CSRF | 5 attempts | execute revert (user clicked the page button) |
| `DELETE` | `/api/v1/app/me/email` | recent-auth + ≥30d since last password change | 1/hour | unbind email (P3 — defer) |

**Why GET-render + POST-execute for revert** (per review-pass): mailbox-scanner pre-fetch (Microsoft ATP / Gmail Safe Links) silently GETs every link in incoming email. A POST-execute-on-GET design lets the scanner *consume* the single-use revert token. A two-step (GET shows a page with a button; POST executes) defeats this entirely.

### 1.2 Error contract — machine-readable + CTA payload

`EMAIL_REQUIRED_FOR_BOOKING` and `EMAIL_REQUIRED_FOR_PAYMENT` errors include:

```json
{
  "success": false,
  "error": {
    "code": "EMAIL_REQUIRED_FOR_BOOKING",
    "message": "Для подтверждения брони и чека добавьте email",
    "cta": {
      "action": "ADD_EMAIL",
      "addEmailUrl": "https://qleex.com/profile/email/add",
      "supportPhone": "+7 (800) 000-00-00",
      "supportEmail": "support@qleex.com"
    }
  }
}
```

Reasoning: client apps (web, TMA, future native) should not hard-code modal copy. The cta payload lets each surface deep-link properly.

### 1.3 OtpType enum extension

Add `EMAIL_ADD` and `EMAIL_CHANGE` to `OtpType` enum (`src/main/kotlin/com/qleex/auth/otp/OtpType.kt:3`). Namespace separation from `EMAIL` (login) so rate-limit buckets do not interfere.

### 1.4 HmacTokenService — generalize as prerequisite

**Promote to a pre-cursor PR** before §1 implementation. Today `UnsubscribeTokenService` (`src/main/kotlin/com/qleex/notifications/unsubscribe/UnsubscribeTokenService.kt`) implements HMAC-signed single-use tokens. We will need the identical primitive for:

- email revert tokens (new)
- email-add hold-tokens (potential)
- 54-ФЗ receipt URL tokens (new, §12)
- email-view-in-browser tokens (§8.6)

**Action**: refactor `UnsubscribeTokenService` → `HmacTokenService<TPayload>` as a no-behavior-change PR. Existing call sites pass `UnsubscribePayload`. Ship as PR-1, then §1 builds on it.

### 1.5 ReAuthService — fresh-OTP + JWT iat (defense-in-depth)

**Decision lock (Open question H#1)**: pick **Option A + force-OTP-on-change**, not iat-only.

- `JwtService.parseAccessToken` exposes `iat` claim (already in JWT standard).
- New `ReAuthService.requireRecentAuth(user, maxAge=5min)` — checks `now - jwt.iat <= maxAge`.
- **BUT** also for high-risk actions (`change-request`, payout-account change, 2FA disable) — force a **fresh email-or-phone OTP** issued in the last ≤2 min. Stored as a single-use marker in Redis (`reauth:user-id:nonce`, TTL 5min). Consumed by the high-risk endpoint.
- Rationale: a 4-min-old JWT iat is "recent" but useless if a hijacker captured the token. Forced OTP proves possession of the second factor.

### 1.6 DB schema (V49 + V49 rollback)

```sql
-- V49__pending_email_changes.sql
CREATE TABLE pending_email_changes (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  old_email TEXT NOT NULL,                      -- value at change-request time (before swap)
  new_email TEXT NOT NULL,
  revert_token_hash TEXT NOT NULL,              -- SHA-256
  old_email_alert_sent_at TIMESTAMPTZ NOT NULL, -- WHEN the alert hit the OLD inbox
  revert_expires_at TIMESTAMPTZ NOT NULL,       -- old_email_alert_sent_at + 24h (not from confirm)
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  finalized_at TIMESTAMPTZ,                     -- non-null after revert window closes
  reverted_at TIMESTAMPTZ,                      -- non-null if user clicked revert
  revoked_at TIMESTAMPTZ,                       -- non-null if support force-revoked
  CONSTRAINT pending_email_changes_terminal_xor CHECK (
    (finalized_at IS NULL OR reverted_at IS NULL) AND
    (finalized_at IS NULL OR revoked_at IS NULL)  AND
    (reverted_at IS NULL OR revoked_at IS NULL)
  )
);
CREATE INDEX idx_pending_email_changes_user
  ON pending_email_changes(user_id);
CREATE UNIQUE INDEX uq_pending_email_changes_token_active
  ON pending_email_changes(revert_token_hash)
  WHERE reverted_at IS NULL AND finalized_at IS NULL AND revoked_at IS NULL;
-- Prevent two users initiating change to same new_email concurrently:
CREATE UNIQUE INDEX uq_pending_email_changes_new_email_active
  ON pending_email_changes(new_email)
  WHERE reverted_at IS NULL AND finalized_at IS NULL AND revoked_at IS NULL;
```

**Revert window anchor**: `old_email_alert_sent_at`, NOT `created_at` or `confirmed_at`. Reasoning (per review-pass): if attacker delays change-confirm by N hours, they cannot extend the victim's revert window. Window is fixed from the moment the OLD inbox was notified.

**No "scheduled cleanup" check constraint** — Postgres CHECK cannot reference `now()`. Instead a daily reaper (`PendingEmailChangeCleanupScheduler`) marks expired rows `finalized_at = revert_expires_at`.

**revoked_at column** — separate from `reverted_at` because support-initiated reversion is a different action than user-clicked revert. Backfilling later requires another migration; cheaper to add upfront.

**Rollback script** (`V49__pending_email_changes_rollback.sql`) committed alongside:
```sql
-- Forward migration is reversible — no data loss for users not currently mid-flow.
-- Operators MUST verify zero rows in pending_email_changes WHERE ... terminal IS NULL
-- before running this rollback (runbook step).
DROP TABLE IF EXISTS pending_email_changes;
```

Ship V49 in a release that does **not** also flip any feature flag.

### 1.7 EmailManagementService — transactional invariants

```kotlin
@Transactional(isolation = Isolation.SERIALIZABLE)
fun confirmEmailChange(userId: UUID, code: String): ChangeResult {
    val pending = pendingEmailChangeRepo.findActiveByUser(userId)
        ?: throw NotFoundException("No pending change")

    // Row-lock on identity to serialize with parallel confirm/revert.
    val identity = userAuthIdentityRepo
        .findEmailIdentityForUpdate(userId)
        ?: throw IllegalStateException("Email identity vanished mid-flow")

    otpCodeService.verify(pending.newEmail, OtpType.EMAIL_CHANGE, code)
        || throw BadCredentialsException("Invalid code")

    identity.providerUserId = pending.newEmail
    userAuthIdentityRepo.save(identity)
    pendingEmailChangeRepo.save(pending.also { it.finalizedAt = Instant.now(clock) })

    // Atomic audit — if any of {audit, identity, pending} fails, all roll back.
    auditService.log(action = "EMAIL_CHANGED", actorId = userId, ...)

    // Send notifications AFTER commit (separate transaction).
    return ChangeResult.success(pending.oldEmail, pending.newEmail)
}
```

`SERIALIZABLE` + row-lock prevents two parallel `change-confirm` requests from interleaving (identity swap race). Parallel requests will fail with Postgres serialization error → Spring retries via `@Retryable(SerializationException::class, maxAttempts=3, delay=50ms)`.

### 1.8 Suppression check at booking-create

`requireVerifiedEmail` must also check the email is not in the suppression list:

```kotlin
fun requireVerifiedEmailForBooking(user: User) {
    val emailId = userAuthIdentityRepo.findVerifiedEmail(user.id!!)
        ?: throwEmailRequired("BOOKING")
    if (emailSuppressionService.isSuppressed(emailId.providerUserId)) {
        throwEmailRequired("BOOKING_SUPPRESSED",
            "Ваш email недоставляем — добавьте другой адрес")
    }
}
```

Open question H#3 lock-in: a suppressed email **blocks** booking. User is forced to add a different email. Rationale: silently allowing booking + skipping confirmation leaves the user without proof-of-booking; legal exposure (38-ФЗ — operator must confirm).

### 1.9 Cache `hasVerifiedEmail(userId)` — booking-create hot path

Wrap with Caffeine local cache, 60s TTL. Explicit invalidation on:

- email-add success
- email-change-confirm success
- email revert success
- suppression-list write for this user's address (webhook handler invalidates by reverse-lookup)

Cache key: `user_id`. Booking-create path avoids identity-table hit on every request.

### 1.10 OTP latency — direct send, not outbox

OTP rendering + send for `email-add-verify` / `email-change-verify` must **not** route through the outbox (latency-sensitive — user typing the code). Direct call to `LifecycleEmailService` (sync pattern, same as `OtpEmailService`).

### 1.11 Frontend (qleex-web + TMA)

- `EmailAddDialog.tsx` — modal triggered by `EMAIL_REQUIRED_FOR_BOOKING` error; OTP-pad reused from auth flow; CTA payload from error response.
- `EmailChangeForm.tsx` in `/profile/security` — show masked current email, button to change.
- `EmailRevertConfirmPage.tsx` at `/email/revert?token=...` — public, single confirm button → POST revert. **Page renders even when scanner pre-fetches**; only the explicit POST is consumed.
- `EmailMissingBanner.tsx` — dismissible 7d, phase-1 nudge.
- Hidden honeypot field in `EmailAddDialog` + Turnstile widget (existing integration).
- All RU-localized (matches admin UI pattern).

### 1.12 Frontend booking guard

`BookingFlow.tsx` catches `EMAIL_REQUIRED_FOR_BOOKING` → opens `EmailAddDialog` → on success retries original booking-create call. Uses error.cta.addEmailUrl for the modal, not hard-coded URLs.

---

## Section 2 — Wire 8 dead templates

| Template | Status / Blocker | ETA |
|---|---|---|
| `new-device-login` | Need: detect first-time deviceId via `trustedDeviceRepository` + UA-parse + SypexGeo city. Wire in `AuthService.saveRefreshToken`. Defense-in-depth: also push notification to known devices ≠ this one. | ~3h |
| `email-change-verify` | Wired in §1 above. | 0 |
| `payment-receipt` | Wire on `PaymentService.markDepositCaptured` after payments-cutover. Fiscal-link via АТОЛ Онлайн / Чек-Онлайн. URL signed short-TTL (per §7.3). | ~3h post-cutover |
| `refund-receipt` | Wire on `PaymentRefundService.kt:79` + `:165`. | ~1h post-cutover |
| `tip-receipt` | Handler for `TIP_RECEIVED` (already published `PaymentService.kt:81-95`). | ~1.5h |
| `data-export-ready` | Requires async DataExport (§5 of §12) — moves out of P1. | ~3h after async export |
| `aftercare-instructions` | Subscribe `BookingEmailSmsNotificationHandler` to `AFTERCARE_SENT` (event from `AftercareScheduler.kt:103`). Add `NotificationContentBuilder` branch. | ~1.5h |
| `booking-no-show` | Subscribe handler to `BOOKING_NO_SHOW` + `AUTO_NO_SHOW`. | ~1h |
| `magic-link-login` | **Explicitly defer** — re-evaluate against passkeys/WebAuthn before building. Magic-link is being phased out in 2026 at top orgs. | — (do not build) |

---

## Section 3 — Orphan events / new templates

| Event | New template? | ETA |
|---|---|---|
| `GIFT_CARD_ACTIVATED` | `gift-card-activated.mjml` (recipient + buyer) | ~3h |
| `WAITLIST_SLOT_AVAILABLE` | `waitlist-slot-available.mjml` — `WaitlistNotificationHandler.kt:46-138` currently push+TG+inbox only; add email leg | ~2h |
| `RECURRING_SERIES_CREATED` | `recurring-series-created.mjml` | ~1.5h |
| `RECURRING_SERIES_CANCELLED` | `recurring-series-cancelled.mjml` | ~1.5h |
| `BIRTHDAY_GREETING` | `birthday-greeting.mjml` (marketing-stream, §11) | ~2h |
| `DAILY_SUMMARY` | `daily-summary.mjml` — currently Telegram-only via `NotificationService.notifyDailySummary` (`NotificationService.kt:381-410`); add email | ~3h |
| `ABANDONED_BOOKING_RECOVERY` | `abandoned-booking-recovery.mjml` (retention) | ~2h |

**New event types + templates** (no event today):

- `MASTER_APPLICATION_APPROVED` — emit on tax-status APPROVE / FNS verification complete. No trigger exists. Add to `MasterModerationService` (or wherever approval lands).
- `MASTER_SALON_INVITED` — `SalonService.inviteMaster()` at `SalonService.kt:138-149` currently auto-assigns without an event. Add `salon_invitation` table + flow.
- `MASTER_PAYOUT_SETTINGS_VERIFIED` — settings verification action exists, no email.
- `BOOKING_REASSIGNED` — event exists but not in handler `supportedTypes`. Both old + new master need a transition email.

---

## Section 4 — Master-side & multi-recipient

**Today: `OutgoingEmail.to: String` — single-recipient invariant** (per review-pass — keep that way). Add separate `OutgoingDigest` type for multi-recipient; do NOT overload `OutgoingEmail` (CC/BCC misuse risk leaks recipient lists).

### 4.1 Salon owner daily digest
- New entity `SalonNotificationPreference(salon_id, owner_id, channel, digest_frequency)`.
- New handler `SalonDigestNotificationHandler` batches booking events by hour/day → one digest email per owner.
- New template `salon-daily-digest.mjml`.

### 4.2 Salon-invitation flow
- New event `MASTER_SALON_INVITED` + table `salon_invitations(id, salon_id, master_user_id, token_hash, status, expires_at)`.
- New template `salon-invitation.mjml` with accept/decline links.
- On accept → assignment happens; on decline → audit only.

### 4.3 Master-side variants
- `booking-no-show` (§2) — master-pov copy.
- `booking-cancelled` (existing) — pass `role` to template; show different copy for master receiving cancellation vs client.

---

## Section 5 — Notification preferences

### 5.1 Per-category granular toggles
Extend `NotificationPreferenceService` from blanket `SuppressionCategory` to:
- Per-event-type toggle (BOOKING_CONFIRMED, REMINDER_24H, REMINDER_1H, REBOOK_REMINDER, BIRTHDAY, …)
- Per-channel within category: email vs push vs SMS vs inbox.
- Quiet hours: no marketing 21:00–09:00 local time (timezone from user).
- "Pause all" — disable for N days (vacation mode).
- "Daily digest mode" — batch non-urgent into one daily email.

### 5.2 Frequency capping — sliding window
**Implementation**: Redis sorted set per user, score=timestamp. Per-send: `ZADD email:freq:$userId $now $delivery_id` + `ZREMRANGEBYSCORE $key 0 $($now - 86400)`. Count = `ZCARD`. Reject if >5 (24h) or >15 (7d). Excludes security-tagged sends (`X-Qleex-Category: SECURITY`).

Fixed-window counters were considered and rejected (per review-pass) — boundary-burst allows 2× cap at window-edge.

### 5.3 Channel routing + push-fallback
- `preferredChannel(userId, category): NotificationChannel` returns user's preference.
- New scheduler `PushToEmailFallbackScheduler` — for category=URGENT push not acked within 5 min → fallback to email.
- `EmailDeliveryService` checks "user actively in app last 60s" via Redis presence key → defers non-urgent to next batch.

---

## Section 6 — Deliverability infrastructure

### 6.1 Postmaster Tools registration (free)
- Google Postmaster Tools — register `qleex.com`. Watch DMARC/DKIM/SPF dashboards.
- Yahoo Sender Hub — same.
- Microsoft SNDS — same.
- ~1h each. Add to `docs/ops-checklists/postmaster-tools.md` (new).

### 6.2 DMARC progression schedule
- Day +14: `p=quarantine, pct=25`
- Day +21: `p=quarantine, pct=100`
- Day +28: `p=reject, pct=10`
- Day +35: `p=reject, pct=100`
- New runbook `docs/runbooks/dmarc-progression.md` with rollback procedure (drop pct to 0 / move policy back to none on alert).

### 6.3 DMARC + TLS-RPT reporting
- Inboxes `dmarc-reports@qleex.com` + `tls-reports@qleex.com` in Yandex 360 (planned per `wobbly-popping-parasol.md`).
- Daily `parsedmarc` (Python, **self-hosted** — no data-residency risk) writes to new `dmarc_reports` table.
- Grafana panel: DMARC failure rate by source domain.

### 6.4 Provider failover plan (RU-market concern)
**Postbox single-provider risk**. Document failover stance:
- Tier 1: Yandex Postbox (primary).
- Tier 2 (standby, contracts not signed): UniSender Go (RU), Mailopost (RU), Mailgun Russia DC.
- During an outage, options:
  - Degrade to SMS-only for booking confirmations (acceptable).
  - Defer non-urgent emails (retention, marketing).
  - Switch to standby via `EmailProvider` interface swap (no code change, config flip).
- Action: add `EmailProvider` swap-test in CI; document degrade procedure in `docs/runbooks/postbox-outage.md`.

### 6.5 Postbox API resilience
- Add Resilience4j circuit-breaker around `YandexPostboxEmailProvider.send` (10 failures in 60s → open). Already partial via existing `resilience4j.postbox` config; verify thresholds + alerts.
- Retry policy: 3 retries with exponential backoff + jitter on transient (5xx, throttle). NEVER retry permanent (400-class).
- Webhook receiver `PostboxWebhookController` already idempotent (V37 dedup + Persistable fix). Add 60s p99 ingest-lag SLO.

### 6.6 BIMI + VMC
- BIMI TXT record + SVG Tiny PS logo — defer until VMC contract decision.
- VMC ($1500/yr DigiCert, RU payment friction) — defer per existing plan.

### 6.7 IP warm-up (only if dedicated)
- Postbox uses shared IPs currently. If we ever move to dedicated, document 4-week warm-up plan (gradual volume ramp + alert on bounce-rate spike).

### 6.8 Inbox placement testing
- Litmus / Email on Acid — **defer** (RU data-residency risk + payment friction).
- Cross-client manual verification per cutover via sandbox identity.

---

## Section 7 — Compliance & legal

### 7.1 Per-template purpose disclosure (152-ФЗ ст.10)
- Today: footer `reasonForReceipt` is a single hard-coded string in `NotificationContentBuilder`.
- Required: per-template + per-role i18n keys. `footer.reason.booking-confirmed.client`, `.master`, etc.
- Action: lift all `reasonForReceipt` strings into `email_{ru}.properties` + `email.properties`.

### 7.2 RFC 8058 one-click POST verification
- Headers already set per `EmailTemplateRenderer.REQUIRED_HEADERS`. Verified via Gmail inbox post-cutover (UI shows "Unsubscribe" button next to sender).
- Add post-cutover canary: list-unsubscribe POST from controlled mailbox → confirm 200 + suppression-list update.

### 7.3 54-ФЗ fiscal receipt delivery
- After payments-cutover, every charge must produce a fiscal receipt deliverable to email or phone.
- New `FiscalReceiptService.issueReceipt(payment): FiscalReceipt` (АТОЛ Онлайн / Чек-Онлайн integration — RU-only providers, OK per data-residency).
- **Receipt URL is sensitive**: sign with short-TTL HMAC token (1h), do not embed bare ОФД URL. Token bound to `(payment_id, user_id)`.
- New runbook `docs/runbooks/ofd-outage.md` — degrade-mode (defer fiscal receipt, retry, user-facing message).

### 7.4 38-ФЗ marketing consent
- Marketing emails (REBOOK_REMINDERS, DAILY_SUMMARY, BIRTHDAY, AFTERCARE_TIPS, ABANDONED_BOOKING) require explicit consent recorded with timestamp + version of the marketing-consent terms.
- Action: verify `ConsentService.hasConsent(userId, ConsentCategory.MARKETING)` is checked in `EmailFeatureFlag.isEnabled` for those categories. If absent, add.

### 7.5 РКН data-export (152-ФЗ ст.14)
- Async export + 30-day retention of generated exports.
- Covered by §2 (data-export-ready wiring) — moved to P2 because requires async DataExport.

### 7.6 Cross-border transfer
- Postbox = Yandex Cloud RU = compliant. No cross-border. Continue.

### 7.7 PII retention for stored email bodies (F47)
- `notification_deliveries` stores `subject`, `html_body`, `plain_body` for retry/audit. Confirm retention window per 152-ФЗ.
- Recommendation: 90-day retention for delivered rows, 30-day for failed (matches AWS SES best practice). New `NotificationDeliveryRetentionScheduler` daily reaper.

### 7.8 Webhook HMAC secret rotation procedure
- Per CLAUDE rules `email-templating.md` Invariant 2 — secret rotation must be documented.
- Add to `docs/runbooks/secrets-rotation.md`: dual-secret window (verify v1 OR v2) → roll Cloud Function env-var → switch backend to v2-only.

---

## Section 8 — Engagement & personalization

### 8.1 Send-time optimization
- `SendTimeOptimizer` schedules marketing/non-urgent to land 09:00–11:00 local user time.
- **Implementation**: delayed-job queue (e.g. `qleex_send_queue` table with `scheduled_for` column + scheduler). **Not** in-process timer — lost on restart.
- Transactional emails always immediate.

### 8.2 Subject line A/B testing
- Stable per-user variant assignment by user-id hash (consistent across resends).
- New table `email_subject_variant_assignments(user_id, template, variant)` for stickiness across the test window.
- Per-template counter `email_send_total{template,variant,result}`.

### 8.3 Personalization tokens
- Beyond name/service/master/time: last visit ("у Анны 2 недели назад"), preferred categories, location-based ("3 мастера в вашем районе"), seasonal copy.
- New `PersonalizationContext` data class populated by query helper; pass into template model.

### 8.4 "From" name personalization
- Bookings: `Анна Тестова через Qleex <noreply@qleex.com>` (raises open rate 5–15% per industry data).
- Security: `Qleex Security <security-noreply@qleex.com>` (separate visible identity).
- Marketing: `Qleex News <news@qleex.com>` (separate subdomain — see §11.2).
- Change per-event-type in `OutgoingEmail.from`.

### 8.5 Reply-to threading
- Reply-to `support+{bookingId}@qleex.com` — bookingId is UUID (not enumerable).
- Inbound parser (Yandex Mail forwarding) creates a `support_ticket` row pre-linked to the booking.
- New `InboundEmailController` + parser; ETA ~6h.

### 8.6 Web-version-of-this-email
- Endpoint `/api/v1/public/email-view/{deliveryId}?token=...` — renders stored `html_body` from `notification_deliveries`.
- HMAC token bound to delivery_id + user_id; 7-day TTL.
- Useful when images blocked or rendering breaks. Top-tier UX (Mailchimp/Postmark).

### 8.7 Calendar invite (.ics attachment)
- Booking-confirmed → attached .ics → user clicks "Add to Calendar".
- `ICalendarBuilder` via `ical4j` (OSS, sanctions-safe).
- Same UID on reschedules; CANCEL .ics on cancellation.
- Attached to MIME via `PostboxRawMessageBuilder` (we already build raw MIME).

### 8.8 Apple Wallet / Google Pay pass
- `.pkpass` attached to booking-confirmed. ~3 days work — **defer** until volume justifies.

### 8.9 Admin UI localization
- All new admin surfaces (EmailManagement, suppression-list mgmt, preferences, campaigns) — RU-first, EN second (matches existing admin pattern).

---

## Section 9 — Anti-abuse & security

### 9.1 Per-user + per-IP daily rate limit
- `EmailFrequencyCap` per §5.2.
- **Per-IP** cap on `/me/email/add` + `/me/email/change-request`: max 10 attempts/hour. Compromised single user account can't generate cross-account spam.

### 9.2 Same-domain throttle (with corp-domain exemption)
- 10 signups per email-domain per hour.
- **Exempt** corporate domains (gmail.com, yandex.ru, mail.ru, outlook.com, icloud.com, proton.me, mailbox.org) — mass false positives otherwise.
- Action: keep an `email_domain_exemptions` table; seed with the top-20 consumer domains.

### 9.3 EmailAbuseDetector — explicit thresholds + actions
| Pattern | Threshold | Action |
|---|---|---|
| Email change within 5 min of password change | 1 event | Audit + alert ops (no auto-action) |
| Email change immediately after device-change | 1 event within 10 min | Audit + alert ops |
| Multiple OTP requests on different addresses by same user in 1h | ≥3 unique addresses | Auto-freeze new requests for 1h + alert ops |
| Bulk signups from same /24 IP block | ≥20/hour | Auto-reject (CAPTCHA challenge) + alert ops |
| Email change to disposable-domain (when blocklist enabled) | 1 event | Reject (when enabled) |

All detector triggers write to `audit_events` with structured metadata.

### 9.4 Account-lockout email
- When `failedLoginAttempts >= N`, send `account-locked.mjml` (new template) with reset instructions.

### 9.5 Suspicious-login email
- Login from geo not in user's last-7-sign-in cluster → send via §2's `new-device-login` path (same template, different `reason` model field).

### 9.6 Honeypot + Turnstile combo
- Honeypot hidden field in `EmailAddDialog` (fail-closed if filled).
- Turnstile (existing integration) on email-add submit. Honeypots alone fail against modern bots.

### 9.7 Email-change-alert masks new email
- "Кто-то меняет email на вашем аккаунте. Если это не вы — нажмите на кнопку отмены ниже."
- New email shown as `n***@example.com` (last visible char of local part + masked rest + domain). Otherwise an inbox compromise reveals the takeover target.

### 9.8 Revert token single-use atomic
- `UPDATE pending_email_changes SET reverted_at = now() WHERE revert_token_hash = $1 AND reverted_at IS NULL AND finalized_at IS NULL AND revoked_at IS NULL RETURNING id` — atomic compare-and-set. Used / expired tokens return 0 rows.

### 9.9 Email-change cooldown
- 48h between successful changes (matches plan default). Match policy with payout-account change cooldown.

### 9.10 Suspicious-pattern audit
- Per review-pass: suspicious patterns write to `audit_events`, not just alert. Needed for post-incident forensics.

---

## Section 10 — Observability / metrics / SLOs

### 10.1 Numerical SLOs (commit alongside code)

| SLI | Threshold | Window | Alert action |
|---|---|---|---|
| `email_send_total{result=success} / total` | ≥99.5 % | rolling 5m | page on-call |
| `email_webhook_ingest_lag` p99 | ≤60 s | rolling 5m | page |
| `email_open_event_persistence_lag` p99 | ≤120 s | rolling 5m | warn |
| `email_bounce_rate` | ≤0.5 % | rolling 1h | page |
| `email_complaint_rate` | ≤0.1 % | rolling 1h | page (Gmail SLA 0.3 %) |
| `email_template_render_error_total` | =0 | rolling 5m | page |
| `email_suppression_growth_rate` Δ | ≤N/1h (calibrate after baseline) | rolling 1h | page |
| `email_send_rate_drop_vs_baseline` | <50 % vs 7d baseline | rolling 15m | page |
| `email_consent_mode_misclassification_total` | =0 | rolling 5m | page (Invariant 1 violation) |

### 10.2 Per-template counters
- `email_send_total{template,locale,role,result,configuration_set}`
- `email_render_error_total{template,reason}`
- `email_management_action_total{action=add|verify|change|confirm|revert|revoke,result}`
- `email_frequency_cap_rejected_total{user_bucket,category}`
- `email_canary_lag_seconds` (synthetic; see §10.6)

### 10.3 Structured logs — delivery_id correlation
- Every log line in the render → send → webhook → engagement pipeline includes `delivery_id`.
- **Never** raw email address in logs. Use `delivery_id` to correlate. PII discipline + traceability + grep-friendliness.

### 10.4 Suppression-list growth alert
- Catches reputation events before bounce-rate dashboard pages. Alert at Δ > 50/hour (calibrate post-cutover).

### 10.5 /actuator/health/email group check
- New health-indicator: Postbox API auth (HEAD on `/v2/email/identities` returns 200) + webhook secret readable from Lockbox + `email_suppression` table reachable.
- Surfaced at `/actuator/health/email` for ops + uptime monitor.

### 10.6 Synthetic canary
- Every 15 min: `EmailCanaryScheduler` sends to a controlled mailbox `canary@qleex.com`.
- Webhook receiver matches Delivery event by `X-Qleex-Canary: $nonce` header.
- Lag from send → Delivery event written to `email_canary_lag_seconds` gauge.
- Alert if no Delivery event within 5 min.
- Catches Postbox/DKIM/DNS regressions end-to-end before users notice.

---

## Section 11 — Marketing-stream activation

### 11.1 Postbox marketing config-set + subdomain
- New SES configuration set `marketing` (separate IP pool, separate reputation, separate suppression-list semantics).
- New subdomain `news.qleex.com` with own DKIM/SPF/DMARC. Protects transactional reputation.

### 11.2 Welcome series (multi-step)
- New `WelcomeSeriesScheduler` + `welcome_series_enrollments` table.
- Day 0: `account-welcome` (already wired).
- Day 3: "find your master" tips.
- Day 7: "first booking discount".
- Day 14: "remind me if no booking yet".

### 11.3 Re-engagement
- `re-engagement-1/2/3.mjml` sequence for users who haven't booked in 60 days. Personalized recommendations.

### 11.4 New-master drip
- Master onboarding: Day 1 portfolio reminder, Day 3 service-setup, Day 7 schedule completion.

### 11.5 Promo campaigns (operator-driven) — **DONE 2026-05-17**
- `/admin/email-campaigns` UI: audience selector (role, booking history, userIds canary) → preview → schedule send.
- Significant infra: `email_campaigns` + `email_campaign_sends` tables (V51), audience-query service, batch processor with Guava RateLimiter throttling.

**Status 2026-05-17**: Code complete on backend (Qleex `cbaf531..b03f436`,
11 commits) + frontend (qleex-web `7f0561e`). Implementation-grade plan
in `~/.claude/plans/qleex-email-campaigns.md`. Full operator kit shipped:
runbooks (flag-on-checklist, pause-resume, bounce-storm, snapshot,
content-review, postbox-quota, flag-on-progress) + Grafana dashboard +
7 Prometheus alerts + DPIA + k6 scenarios + V56 two-operator approval +
pre-flight readiness script. Outstanding = ops only (tofu / Lockbox /
Postbox quota / DPIA signatures / Phase D-G dry-runs); see
`docs/runbooks/email-campaigns-flag-on-progress.md`.

ETA Section 11: 25–40h. Defer until product-marketing function exists in the company.

---

## Section 12 — Receipts & financial (54-ФЗ)

§ moved to post payments-cutover.

- `payment-receipt` (§2) + fiscal-link service (§7.3)
- `refund-receipt` (§2)
- `tip-receipt` (§2)
- Monthly statement to active masters
- Tax-deductible receipt with proper Russian tax disclosure (verify with legal counsel)

---

## Section 13 — Operational tooling

### 13.1 paymentsEnabled query param in EmailPreviewController
**~10 min change**. `EmailPreviewController.renderHtml` (`src/main/kotlin/com/qleex/internal/EmailPreviewController.kt:64-73`) accepts only `locale` + `role`. Add `paymentsEnabled` query param overriding the model var. Lets QA preview both branches without flipping global flag.

### 13.2 Email-version archive (admin UI)
- Render `notification_deliveries.html_body` for ops debugging.
- "What email did user X receive at 14:32?"

### 13.3 Email diffing tool
- Side-by-side comparison of two delivery rows.

### 13.4 Pre-send validation in CI
- `compileEmailTemplates` already invokes `html-validate`.
- **Add as PR gate**:
  - Size cap: rendered HTML > 102 KB (Gmail clip threshold) → fail PR.
  - Link checker: every `href` resolves against staging URL map; 404 → fail.
  - Required-headers assert: `OutgoingEmailHeadersTest` parametrized matrix automatically includes any new template (auto-discovery, not explicit registration).
  - `.txt` companion file present.
  - i18n keys present in both `email_ru.properties` AND `email.properties`.
  - EmailPreviewFixtures fixture present.
  - `compileEmailTemplates` output matches re-compile (no drift between MJML and committed HTML).

### 13.5 Suppression-list admin UI
- Already built (`EmailSuppressionAdminController` from prior session).

### 13.6 Bounce simulation
- `POST /api/v1/admin/postbox/simulate-event { deliveryId, eventType }` — dev/staging only. Lets ops test suppression-flow without real mail.

### 13.7 Send-from-template ad-hoc tool
- Operator picks template + recipient + custom model → sends. For one-off support communications.

### 13.8 Shadow-send for new templates
- `app.email.shadow-send.<template>: <fraction>` — render + route to sink mailbox before cutover.
- Lets ops verify rendering across recipient cohorts without affecting production users.

### 13.9 Per-template kill-switch
- `app.email.template.<name>.enabled: bool` — required if one template tanks reputation.
- Flipping switch stops sends within 60s (config-driven, no redeploy).

### 13.10 Runbook updates
- Update `docs/runbooks/email-deliverability.md` + `email-templates.md`.
- NEW: `bounce-rate-spike.md` — diagnosis tree, kill-switch order, Postbox support contact.
- NEW: `dmarc-reject-spike.md` — likely SPF/DKIM rotation; rollback DMARC pct.
- NEW: `ofd-outage.md` — fiscal-receipt degrade-mode.
- NEW: `lost-both-emails-recovery.md` — support recovery flow for user who lost access to both old + new email.
- NEW: `postbox-outage.md` — degrade procedure + failover-provider trigger.
- NEW: `postmaster-tools.md` — registration walkthrough for Google/Yahoo/Microsoft.
- NEW: `dmarc-progression.md` — schedule + rollback at each pct step.

### 13.11 CLAUDE.md email-templating contract
- Update with §1 new endpoints + new invariants (single-recipient `OutgoingEmail`; revert window anchored on alert-sent-at; per-template kill-switch).

---

## Section 14 — Phased rollout (per review-pass)

### 14.1 Pre-flight checklist (gate to phase 0)
- DMARC progression schedule committed.
- Postmaster Tools registered (Google/Yahoo/Microsoft).
- Suppression-list snapshot taken (S3, dated).
- Synthetic canary green for 24h.
- Health-check `/actuator/health/email` green.

### 14.2 Phases (config-driven, fractional)

| Phase | Action | Trigger | Gate |
|---|---|---|---|
| **0** | Backend email-add/verify endpoints deployed, `app.email.management.enabled=true`, all other flags OFF | V49 + code shipped (V49 ship is separate release from any flag flip) | health green for 24h |
| **1** | Frontend modal + banner. No hard-block. Watch add-rate | Phase 0 prod-stable 7d | adoption metric |
| **2** | TG-bot push to phone-only users | Phase 1 live 14d | … |
| **3** | Hard-block in `BookingService.createBooking`, **rollout 5% → 25% → 50% → 100%** with 24h between steps | Phase 2 live 14d | per-step booking-error-rate watch |
| **4** | Hard-block in `PaymentService.create` (separate flag `app.email.required-for-payment`) | Phase 3 done + payments=ON | per-step payment-error-rate watch |
| **5** | Granular preferences UI | Phase 3 done 30d | adoption |

### 14.3 Config schema (replaces single boolean)

```yaml
app:
  email:
    management:
      enabled: ${EMAIL_MANAGEMENT_ENABLED:false}
    required-for-booking:
      enabled: ${EMAIL_REQUIRED_FOR_BOOKING:false}
      rollout-percent: ${EMAIL_REQUIRED_FOR_BOOKING_PCT:0}     # 0..100
      allowlist-roles: ${EMAIL_REQUIRED_FOR_BOOKING_ROLES:}     # comma-separated; empty=all
      allowlist-cities: ${EMAIL_REQUIRED_FOR_BOOKING_CITIES:}   # empty=all
      denylist-user-ids: ${EMAIL_REQUIRED_FOR_BOOKING_DENY:}    # escape valve for VIP users
    required-for-payment:
      # mirrors required-for-booking shape; SEPARATE keys to decouple rollback
    template:
      booking-confirmed: { enabled: true }
      payment-receipt: { enabled: false }
      # ... per-template kill-switch for every template
    shadow-send:
      new-template-x: 0.05   # render + send to sink-mailbox at 5%
```

User-id rollout determined by stable hash: `crc32(user_id.toString()) % 100 < rollout_percent`.

### 14.4 Communications plan
- 30d before Phase 3 (any % > 0): in-app banner.
- 14d before: push notification.
- 7d before: in-app modal on app open.
- Day 0: hard block (at the chosen %).

### 14.5 Customer-support readiness
- CS runbook: "user can't book because no email" → walk through email-add.
- New ticket category: `EMAIL_ADD_HELP`.
- Lost-both-emails recovery procedure in `docs/runbooks/lost-both-emails-recovery.md`.

### 14.6 Auto phase-back trigger
- Define: booking-create error rate +50% over 7d baseline → automatic flag flip to 0%, page on-call.
- Manual phase-back also possible via flag-flip in <60s.

---

## Section 15 — Critical files

### Backend (new)
- `src/main/kotlin/com/qleex/auth/email/EmailManagementController.kt`
- `src/main/kotlin/com/qleex/auth/email/EmailManagementService.kt`
- `src/main/kotlin/com/qleex/auth/email/PendingEmailChange.kt` (entity + repo)
- `src/main/kotlin/com/qleex/auth/email/EmailChangeTokenPayload.kt`
- `src/main/kotlin/com/qleex/common/security/HmacTokenService.kt` (generalized from UnsubscribeTokenService)
- `src/main/kotlin/com/qleex/auth/ReAuthService.kt`
- `src/main/kotlin/com/qleex/notifications/EmailFrequencyCap.kt`
- `src/main/kotlin/com/qleex/notifications/EmailAbuseDetector.kt`
- `src/main/kotlin/com/qleex/notifications/canary/EmailCanaryScheduler.kt`
- `src/main/kotlin/com/qleex/notifications/digest/SalonDigestNotificationHandler.kt`
- `src/main/kotlin/com/qleex/notifications/transport/EmailHealthIndicator.kt`
- `src/main/kotlin/com/qleex/payments/fiscal/FiscalReceiptService.kt` (post-cutover)
- `src/main/resources/db/migration/V49__pending_email_changes.sql` (+ rollback script)
- `src/main/resources/email-src/email-add-verify.mjml`
- `src/main/resources/email-src/email-change-alert.mjml`
- `src/main/resources/email-src/email-changed-confirmed.mjml`
- `src/main/resources/email-src/email-reverted.mjml`
- 4 plain-text companions
- New runbooks in `docs/runbooks/`

### Backend (modify)
- `src/main/kotlin/com/qleex/auth/otp/OtpType.kt` — add `EMAIL_ADD`, `EMAIL_CHANGE`
- `src/main/kotlin/com/qleex/auth/AuthService.kt` — `hasVerifiedEmail()` helper + Caffeine cache
- `src/main/kotlin/com/qleex/bookings/BookingService.kt:96` — `requireVerifiedEmailForBooking` guard
- `src/main/kotlin/com/qleex/notifications/transport/LifecycleEmailService.kt` — send methods for 4 new templates
- `src/main/kotlin/com/qleex/notifications/transport/postbox/YandexPostboxEmailProvider.kt` — verify retry policy
- `src/main/kotlin/com/qleex/notifications/content/EmailPreviewFixtures.kt` — seeds for new templates
- `src/main/kotlin/com/qleex/internal/EmailPreviewController.kt` — `paymentsEnabled` query param
- `src/main/kotlin/com/qleex/common/exception/ErrorCode.kt` — `EMAIL_REQUIRED_FOR_BOOKING`, `EMAIL_REQUIRED_FOR_PAYMENT`
- `src/main/resources/application.yml` — config schema per §14.3
- `src/main/resources/messages/email/email_ru.properties` + `email.properties` — i18n
- `infra/terraform/modules/postbox/main.tf` — alert definitions (§10)
- `CLAUDE.md` email-templating contract section

### Frontend (qleex-web new)
- `src/components/email/EmailAddDialog.tsx`
- `src/components/email/EmailChangeForm.tsx`
- `src/components/email/EmailMissingBanner.tsx`
- `src/pages/email/revert.tsx` (public confirm page)
- `src/lib/api/email.ts` (client for /me/email/* endpoints)

### Frontend (modify)
- `src/features/auth/BookingFlow.tsx` — handle `EMAIL_REQUIRED_FOR_BOOKING` with CTA payload
- `src/openapi.json` regen after backend ships

### Tests (new)
- `src/test/kotlin/com/qleex/auth/email/EmailManagementServiceTest.kt`
- `src/test/kotlin/com/qleex/auth/email/EmailManagementControllerTest.kt`
- `src/test/kotlin/com/qleex/auth/ReAuthServiceTest.kt`
- `src/test/kotlin/com/qleex/integration/EmailChangeFlowIntegrationTest.kt`
- `src/test/kotlin/com/qleex/integration/EmailChangeRaceTest.kt` (property test)
- `src/test/kotlin/com/qleex/notifications/EmailFrequencyCapTest.kt`
- `src/test/kotlin/com/qleex/notifications/EmailAbuseDetectorTest.kt`
- `src/test/kotlin/com/qleex/integration/PostboxContractTest.kt` (sandbox)
- `e2e/email-management.spec.ts` (qleex-web)
- `k6/email-add-burst.js` (load)

### Tests (modify)
- `src/test/kotlin/com/qleex/notifications/content/EmailHtmlSnapshotTest.kt` — regenerate snapshots
- `src/test/kotlin/com/qleex/notifications/content/OutgoingEmailHeadersTest.kt` — auto-discover new templates
- `src/test/kotlin/com/qleex/bookings/BookingServiceTest.kt` — booking-create with suppressed email path

---

## Section 16 — Verification

### Unit + integration
- `./gradlew test` — full suite green (currently 3382+; new tests add ~30+ cases).
- `./gradlew integrationTest --tests '*EmailChangeFlow*'`.
- `./gradlew integrationTest --tests '*PostboxContract*'` — contract test against Postbox sandbox.
- `./gradlew ktlintMainSourceSetCheck`.

### Templates + snapshots
- `./gradlew compileEmailTemplates`.
- `./gradlew test --tests '*EmailHtmlSnapshotTest'`.
- `./gradlew test --tests '*EmailAccessibilityTest'`.
- `./gradlew test --tests '*OutgoingEmailHeadersTest'` — auto-discovered.
- Strict guard from prior session: no `??\w+_\w+??` substring in any render.
- PR gates per §13.4.

### Load
- `k6 run k6/email-add-burst.js` — 5× normal QPS for 10 min, no SLO breach.

### Property tests
- Revert-window ordering invariants for all `(t_send, t_confirm, t_now)` permutations.

### Manual end-to-end (sandbox Postbox)
- Full add → change → revert flow with real DB.
- Cross-client rendering verification: Gmail / Yandex Mail / Mail.ru / Outlook 365 / Apple Mail / ProtonMail.
- Dark-mode verification on iOS Mail + Outlook.com.

### Staging soak
- Synthetic canary green for ≥24h before any prod rollout flip.

### Production verification (per phase)
- After Phase 0 prod deploy + flag-on: 24h watch dashboard for SLOs.
- After each Phase 3 % increase: 24h booking-error-rate watch + rollback-ready.

---

## Section 17 — Production-grade upgrades (review-pass integrated)

Cross-references the inline upgrades made throughout sections 1–14.

| Topic | Inline reference |
|---|---|
| Gradual rollout w/ % cohort gating | §14.3 |
| Canary / dark launch | §13.8 shadow-send, §10.6 synthetic canary |
| SLO/SLI numerical commitments | §10.1 |
| Alert thresholds attached to deploy gates | §10 |
| CI link-checker + size-clip + auto-discover | §13.4 |
| Defense in depth — second-channel notification on email change | §1.11 revert page + §1 push notif to known device (TODO add explicitly) |
| Per-template kill-switch | §13.9 |
| Per-IP rate limit alongside per-user | §9.1 |
| Sliding-window frequency cap | §5.2 |
| Suppression check at booking gate | §1.8 |
| Atomic transaction around finalize-change | §1.7 |
| Revert TTL anchored to alert-sent-at | §1.6 |
| Honeypot + Turnstile combo | §9.6 |
| New-email mask in change-alert | §9.7 |
| Single-use revert via atomic UPDATE-RETURNING | §9.8 |
| Provider failover documented | §6.4 |
| Circuit breaker + retry policy | §6.5 |
| Webhook secret rotation procedure | §7.8 |
| Sanctions-safe deps (ical4j, parsedmarc) | §6.3, §8.7 |
| OFD URL signed short-TTL | §7.3 |
| Auto phase-back trigger | §14.6 |
| Health-check group for email | §10.5 |
| `/email/revert` GET-render + POST-execute (scanner-safe) | §1.1 |
| CTA payload in error responses | §1.2 |
| Separate flag for payments-required-email | §14.3 |
| HmacTokenService prerequisite refactor | §1.4 |
| OutgoingDigest separate type (don't overload OutgoingEmail) | §4 |
| revoked_at column on pending_email_changes | §1.6 |
| Migration ships separately from flag flip | §14.2 |
| Admin UI RU-localized | §8.9 |

---

## Section 18 — Acceptance criteria

### Functional
- New phone-only user completes email-add (request + verify) in one session; verified UserAuthIdentity created.
- Email-change requires fresh OTP on new address; security alert lands at old address with revert link.
- Revert link clicked within 24h of alert-sent restores prior identity; second click is no-op (single-use).
- `EMAIL_REQUIRED_FOR_BOOKING` error returns machine-readable code + CTA payload; frontend renders modal from payload.
- EmailManagementController returns 409 on race (duplicate new-email) with disambiguated codes.
- Suppressed email blocks booking-create with `EMAIL_REQUIRED_FOR_BOOKING_SUPPRESSED`.

### Reliability
- Email send pipeline SLO: ≥99.5 % success / 5m rolling.
- Webhook ingest lag p99 < 60s.
- Render returns no `??key_locale??` placeholders (strict guard).
- Suppression-list writes idempotent under webhook replay.
- All-or-nothing transaction around finalize-change (identity swap + pending update + audit). Tested.

### Security
- 3 email invariants (consent gate / HMAC+replay / 8 headers) green across new templates.
- Email-change-alert never leaks full new email.
- Revert token single-use, HMAC-keyed, hashed at rest, atomically consumed.
- Re-auth required for change-request (5-min freshness + fresh OTP).
- Per-IP + per-user rate limits documented + tested.

### Performance
- `/me/email/add` p95 < 800ms (excluding Postbox send latency).
- `/me/email/verify-add` p95 < 300ms.
- Booking-create overhead from `requireVerifiedEmail` ≤ 5ms p95 (cached).
- k6 5× normal QPS sustained 10min: no SLO breach.

### Observability
- Per-template counter `email_send_total{template,locale,role,result}` populated for all new templates.
- 9 alerts wired (per §10.1).
- Synthetic canary green for 24h pre-prod-flip.
- `delivery_id` traceable end-to-end in logs; no raw email PII.

### Operational
- Runbooks for: bounce spike, DMARC reject spike, OFD outage, lost-both-emails, Postbox outage.
- DRI named per section (§22).
- Per-template kill-switch verified by flipping in staging.
- DMARC progression schedule committed with dates.
- Suppression-list snapshot taken before Phase 3.

### Testing
- Unit + WebMvc + integration tests for all new endpoints (happy + 7 negative paths each).
- Property test on revert-window ordering.
- Contract test against Postbox sandbox in CI.
- Snapshots regenerated and reviewed (not blind-accepted).
- Existing 3382+ tests green; coverage ≥ baseline.

### Rollback
- Each phase has explicit, tested rollback ≤ 10min wall-clock.
- V49 reversible via committed rollback script.
- Flag-flip rollback decoupled from code rollback.
- In-flight `pending_email_changes` rows reach terminal state before rollback completes.

---

## Section 19 — Safe implementation checklist (Section 1 only)

Re-derive for subsequent sections.

1. Verify current state in repo (do not assume from plan):
   - Confirm `EmailManagementController/Service` absent via `grep`.
   - Confirm `OtpType` current values; no existing `EMAIL_ADD`/`EMAIL_CHANGE`.
   - Confirm `UnsubscribeTokenService` extractable shape.
   - Confirm `BookingService.createBooking` line 96 insertion point.
   - Confirm `pending_email_changes` does not exist.

2. Identify public contracts that must stay unchanged: `OutgoingEmail` shape, `ApiResponse<T>` envelope, webhook HMAC contract, all 8 compliance headers, all 13 currently-wired templates.

3. **PR-1**: Lift `UnsubscribeTokenService` → `HmacTokenService<T>` as no-behavior-change refactor. Ship standalone.

4. **PR-2**: Add config keys per §14.3, all default OFF. `OtpType` enum extension. `ReAuthService` (Option A iat + Redis fresh-OTP marker). Ship standalone — no behavior change yet.

5. **PR-3** (V49 — ships in release that does NOT flip flags):
   - `pending_email_changes` migration + rollback script.
   - `EmailManagementService` + `EmailManagementController` behind master flag.
   - `LifecycleEmailService` extended with 4 new template methods.
   - 4 new MJML + .txt + RU/EN i18n + EmailPreviewFixtures + auto-discovered snapshots.
   - `paymentsEnabled` query param on EmailPreviewController.
   - `EmailHealthIndicator`.
   - `EmailCanaryScheduler` (sink mailbox env-configurable).
   - Unit / WebMvc / integration tests (per Section 16).

6. **PR-4** (no flag flip; observability):
   - Metrics + structured logs with delivery_id.
   - Alert definitions in `infra/terraform/modules/postbox/`.
   - Runbook updates.

7. **PR-5** (Phase 0 ENABLE):
   - Flip `app.email.management.enabled=true` via config-only deploy. 7-day soak.

8. **PR-6**: `hasVerifiedEmail()` + Caffeine cache. `requireVerifiedEmailForBooking` guard behind separate flag (default OFF). Suppression check in same guard.

9. **PR-7** (Phase 1):
   - Frontend `EmailAddDialog`, `EmailMissingBanner`, `EmailRevertConfirmPage`.
   - i18n localization.
   - 14-day in-app banner soak.

10. **PR-8** (Phase 2):
    - TG-bot push to phone-only users.
    - Adoption-metric dashboard.

11. **PR-9** (Phase 3 fractional rollout):
    - `app.email.required-for-booking.rollout-percent: 5` via config-only deploy. 24h watch.
    - Then 25, 50, 100 with 24h between.

12. **Hold validation window** ≥14 days at 100% before removing legacy "no-email user" code paths.

---

## Section 20 — Open questions (resolve before §1 starts)

1. **Re-auth strategy lock-in (H#1)**: Option A iat + fresh-OTP combo. **Locked in — see §1.5**.
2. **Hard-block trigger ownership**: who signs off on flipping `required-for-booking` to 100%? Product + ops + legal. Define real names in §22.
3. **Suppressed-email-at-booking policy (H#3)**: **Locked in — block + force re-add (§1.8)**.
4. **Revert-window scanner risk**: **Locked in — GET-render + POST-execute (§1.1)**.
5. **Email-change cooldown 48h**: keep 48h; match payout-account-change cooldown policy.
6. **Cross-border / fallback provider**: see §6.4 — documented stance, contracts not signed yet. Decision: degrade-to-SMS-only acceptable for short Postbox outages; commit failover-provider contract before Q3 2026.
7. **54-ФЗ ownership**: which team owns АТОЛ/Чек-Онлайн contract? Define in §22.
8. **Marketing subdomain `news.qleex.com`**: legal/brand sign-off + separate DKIM/SPF/DMARC. Defer until Section 11 activation.
9. **Calendar invite (.ics) in v1?** — recommend YES, high-ROI, OSS dep, ~6h work.
10. **Welcome series multi-step?** — defer until product-marketing role exists.
11. **DMARC `p=reject` rollout schedule** — schedule §6.2 acceptable to product?
12. **Disposable-email blocklist** — defer per prior decision; re-evaluate after Phase 3 abuse-rate.

Items Claude Code verifies in the repo (not asked):
- `OtpCodeService` current rate-limit values + extension surface.
- `UnsubscribeTokenService` exact API to generalize.
- `RateLimitFilter` exact key strategy.
- `BookingService.createBooking` exact signature + transaction boundary at line 96.
- `EmailDeliveryService` consent-gate path — `requireVerifiedEmail` must not bypass.
- `NotificationDeliveriesRepository` content-column retention.
- `EmailPreviewController` query-param parsing pattern.
- Whether `SuppressionCategory` enum already includes transactional-blocker semantics.
- `OutgoingEmailHeadersTest` parametrisation source — confirm auto-discovery.

---

## Section 21 — Non-negotiable guardrails

1. **Three email invariants remain green** (CLAUDE rules `email-templating.md`):
   - Analytics-consent gating (FULL only for TRACKED config-set) — both layers (send-time + webhook-time).
   - HMAC + 5-min replay window on `/api/v1/webhooks/postbox`.
   - 8 compliance headers per send.
   No PR loosens an assertion on these three.

2. **Defaults OFF, fractional gating, single-flag-flip rollback** — every new behavior (management endpoints, required-at-booking, required-at-payment, frequency cap, per-template enables) ships disabled and rolls back via config-only flag flip without redeploy.

3. **No PII in logs/metrics; delivery_id-only correlation** — raw email addresses never leave the DB row; suppression operations idempotent + audit-logged; revert tokens single-use + atomically consumed.

---

## Section 22 — Ownership / DRIs

Fill in before §1 starts (proposed names — confirm with team):

| Section | DRI (proposed) | Escalation contact |
|---|---|---|
| §1 Email management | Backend lead | Product owner |
| §6 Deliverability infra | Ops / SRE lead | DevOps lead |
| §7 Compliance & legal | Legal / Compliance + Backend | CTO |
| §10 Observability | Ops / SRE lead | Backend lead |
| §11 Marketing-stream | Product-marketing (when role exists) | Product owner |
| §12 Receipts / fiscal | Backend + Finance | Compliance |
| §14 Migration | Product + Backend + CS | CTO |

7-day watch window per phase, named owner + escalation contact. Auto phase-back trigger documented in §14.6.

---

## Estimates summary

| Section | Item | ETA | Priority | DRI |
|---|---|---|---|---|
| 1 | Email add/change/revert + mandatory at booking | 7d | P0 | Backend lead |
| 2 | Wire 8 dead templates | 12h (excl. magic-link) | P1 | Backend lead |
| 3 | Add 7 missing templates | 15h | P2 | Backend lead |
| 4 | Master-side + multi-recipient (digest + invite) | 10h | P2 | Backend lead |
| 5 | Notification preferences UI + frequency cap | 12h | P1 | Backend lead |
| 6 | Deliverability infra (Postmaster, DMARC, dashboards, failover) | 12h | P1 | Ops |
| 7 | Compliance gaps | 6h | P1 (blocks payments cutover) | Compliance + Backend |
| 8 | Engagement / personalization (sender name, .ics, web-view) | 15h | P2 | Backend |
| 9 | Anti-abuse | 6h | P1 | Backend |
| 10 | Analytics dashboards + SLOs + canary | 10h | P1 | Ops |
| 11 | Marketing-stream activation | 25–40h | P3 | Product-marketing |
| 12 | Receipts (post payments-cutover) | 10h | P1 at cutover | Backend + Finance |
| 13 | Operational tooling | 8h | P2 | Backend + Ops |
| 14 | Migration phases | 2 weeks calendar | tracks Section 1 | Product + CS |

**Total dev work**: ~155 hours = **~20 working days** for a focused engineer. Excluding marketing-stream (Section 11) and post-cutover (Section 12) → ~120h = **15 days**.

---

## Suggested order

1. **Pre-cursor PRs** (1 day): HmacTokenService refactor + config schema + OtpType extension + ReAuthService.
2. **Section 1** (5 days): Backend email management + mandatory-at-booking guard + 4 templates + tests + observability.
3. **Section 9 + 10** in parallel with §1 frontend (2 days): rate limits + SLOs + canary.
4. **Section 5** (1.5 days): Notification preferences foundation.
5. **Section 7** (1 day): Compliance gaps for 54-ФЗ readiness.
6. **Section 6** (1.5 days): Deliverability infra (Postmaster Tools, DMARC schedule).
7. **Section 2** in batches (1.5 days): wire dead templates excl. magic-link.
8. **Section 13** (1 day): operational tooling (preview param, version archive, runbook updates).
9. **Section 8** quick wins (1 day): sender name, .ics, web-view.
10. **Sections 3 / 4 / 10 / 11 / 12** — as the relevant flows activate.

End of plan.
