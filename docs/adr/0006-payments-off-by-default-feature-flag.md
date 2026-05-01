# 0006. Payments behind a feature flag (`PAYMENTS_ENABLED`, default `false`)

Date: 2026-04-12
Status: Accepted

## Context

The product can run in two modes:

- **Online settlement**: client pays through T-Bank acquiring at booking,
  platform holds funds, releases to master after `COMPLETED`. Requires
  acquiring contract, OFD setup, fiscalization (54-ФЗ), refunds API,
  webhook auth, payouts.
- **Offline settlement**: client pays the master in cash or by transfer at
  the appointment. The platform records the booking but moves no money.
  No acquiring, no OFD, no payouts.

The first launch is offline-only — the legal + ops surface for online
settlement is large (T-Bank merchant agreement, OFD provider, samozanyatyy
налоги). We needed to ship the platform without blocking on those.

## Decision

`PAYMENTS_ENABLED` is a top-level feature flag (currently a Spring
`@Value("${app.payments.enabled:false}")`, will migrate to
`FeatureFlagService.isEnabled("payments.enabled")` per ADR 0010).

When `false`:
- Booking flow skips the T-Bank Init call.
- "Pay" CTA is hidden in the frontend; "Book" is the only action.
- Master sees the offline-settlement disclosure on every booking detail.
- Earnings/revenue UI continues to render (it reads `service_price_snapshot`
  for analytics — no money flow).

When `true`:
- Every booking creates a `payment` row in `PENDING`.
- Webhook handler captures + fiscalizes via T-Bank.
- Refund and payout schedulers run.

Code DONE per `423341b`. Mode lock for the launch is `PAYMENTS_ENABLED=false`
(qleex-web v1.3.0, "Offline Settlement Mode").

## Consequences

**Easier:**
- Launch decoupled from acquiring contract. Product is shippable on day 1.
- Ops can flip the flag in <30 seconds once T-Bank goes live.
- Tests run in both modes — `vi.stubEnv('NEXT_PUBLIC_PAYMENTS_ENABLED', 'true')`
  in vitest, profile/property in JUnit.

**Harder:**
- The flag has to be checked everywhere money would have flowed — booking
  service, refund service, payout service, frontend earnings UI, admin
  reports. About 30 call sites today; audited in `paymentVisibility.ts`
  (frontend) and grepped for `paymentsEnabled` in backend.
- The "off" path can't fall behind — if we add a new payment-coupled feature,
  we have to remember to gate it.

**Traded off:**
- Tying the flag to `@ConditionalOnProperty` (startup-time) means flipping
  it requires a redeploy, not a hot toggle. Acceptable: this isn't an A/B
  test, it's a launch gate.
