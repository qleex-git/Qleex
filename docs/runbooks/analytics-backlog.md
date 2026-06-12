# Admin Analytics — remaining backlog (post Phases 1–5)

Status after the 2026-06 analytics build. Phases 1–5 shipped (per-booking offline-safe
revenue, per-user, master detail/ops/service-mix/peak-times, support-analytics, booking-chat,
admin tickets, moderation queue, staff-activity, exec-strip). This file tracks what is
**intentionally not yet built**, so it is neither lost nor re-discovered as a "gap".

## A. Low-value-now ready metrics (safe, additive — build when traffic/payments warrant)

These reuse existing data but currently read ~0 (platform is pre-launch / `PAYMENTS_ENABLED=false`),
so they were deprioritised. Each is an additive endpoint + UI, no migration, no core-flow change.

- **DAU trend** from `daily_stats.active_users`. NOTE: `daily_stats` stores a per-day *count*,
  not user ids → true WAU/MAU (distinct over 7/30d) needs `analytics_events`/sessions, not a
  sum of daily counts. Build DAU trend now; WAU/MAU when an event/session source exists.
- **Finance (online only):** refund-rate & reasons (`refunds`), payout success/fail (`payouts`),
  gift-card liability `SUM(balance_kopecks)`, deposit-vs-full. All 0 until payments are ON.
- **Trust & safety snapshot:** device risk (`trusted_devices.risk_score`), failed-OTP spikes
  (`otp_codes.attempts`), deletion-pipeline counts (`users.status='PENDING_DELETION'`),
  legal-acceptance coverage. Operational; low signal pre-launch.
- **Occupancy** (booked vs available minutes per master): needs the schedule×period×vacation
  math from `salons/SalonAnalyticsQueries.getOccupancy` adapted per-master. The **peak-times
  heatmap** already ships as a capacity proxy.

## B. NEEDS-COLLECTION (Phase 6) — each is its own plan + migration + core-flow instrumentation

These are NOT additive analytics — they change core flows (booking creation, signup, ticket
close, payment webhooks) and/or need product decisions. Do NOT bundle blindly; one focused PR
each, with its own migration (V12+) and tests.

| Item | Migration | Instrumentation / blast radius |
|---|---|---|
| `bookings.source` (SEARCH/FAVORITE/REBOOK/DIRECT/GIFT_CARD) | V12 add column + CHECK | every FE booking-creation entry point must pass `source`; `BookingService.create` records it. Channel attribution + RevPASH. |
| `session_id` on booking + search→view→book→complete→rebook funnel | V12 add column | session/anon-id tracking in FE + `analytics_events`; end-to-end conversion. |
| CSAT / NPS per ticket & booking | V12 new ratings table | new UX on ticket close + post-booking; support-quality + product NPS. |
| Cohort tag at signup | V12 add column | signup flow sets cohort; clean LTV/retention cohorts. |
| `user_restrictions` / `abuse_reports` | V12 new tables | admin UI + **enforcement** in auth/booking guards (not just analytics). |
| Chargebacks | V12 new table | payment-provider webhook handlers. |

## C. Already done (do not rebuild)
- **`STAFF_LOGIN` audit** — exists in `StaffAuthService` (STAFF_LOGIN, STAFF_LOGIN_FAILED,
  STAFF_ACCOUNT_LOCKED, OTP_SENT). Logout is stateless JWT; no explicit row by design.
- **Client repeat-rate / churn / LTV** — the **Clients** analytics tab (`ClientInsightsQueries`).
- **Email open/click engagement** — the **Notifications** tab (`NotificationAnalyticsQueries`).

## Design invariants (see also memory `analytics-design-decisions`)
Separate-columns money model (gross vs GMV, never summed); `netBooked` ≠ `netCollected`
(refunds stay payment-side); sensitive-reads throttled (Redis NX EX 5min, fail-open);
money is Long-kopecks end-to-end. These are deliberate — not bugs.
