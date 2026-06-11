# Analytics Metric Dictionary

One number = one definition. Every admin-analytics money metric below maps to an
exact SQL predicate and a single source table. When a dashboard label is ambiguous
("выручка"), this file is the tie-breaker. All money is **kopecks (Long)**; the
display layer divides by 100 for rubles.

## Settlement source is per-booking, never a global flag

A booking contributes **payment-settlement** metrics if and only if it has a
captured payment:

```sql
EXISTS (SELECT 1 FROM payments p WHERE p.booking_id = b.id AND p.status = 'CAPTURED')
```

Every other completed booking contributes **booking-derived** revenue from its
price snapshot. `PAYMENTS_ENABLED` / "Offline vs Online" is a presentation banner,
**not** a query switch — a period spanning the payments cutover is therefore never
double-counted nor under-counted. **Never subtract a payment-domain field from a
booking-domain field**; the two families live in separate DTO columns
("по броням" vs "по платежам").

## Booking-derived (offline-safe) — `BookingRevenueQueries`

`service_price_snapshot_kopecks` is **gross (pre-discount)**: `BookingService` and
`PaymentCreationService` compute `effectivePrice = snapshot − discount`, so the
snapshot itself excludes discounts. Period filter is half-open `[from, to)`.

| Metric | SQL |
|---|---|
| `masterRevenueGrossKopecks` | `SUM(service_price_snapshot_kopecks)` WHERE `status='COMPLETED' AND completed_at >= from AND completed_at < to` |
| `discountsKopecks` | `SUM(discount_amount_kopecks)` — same filter |
| `giftCardsKopecks` | `SUM(gift_card_amount_kopecks)` — same filter |
| `netBookedKopecks` | `gross − discounts − giftCards` (computed in Kotlin; pure booking-side) |
| `platformCommissionKopecks` | `0` — commission is not charged in the current model |
| `masterNetKopecks` | `gross − commission` ⇒ `== gross` while commission is 0 |
| `bookedPipelineKopecks` | `SUM(service_price_snapshot_kopecks)` WHERE `status IN ('PENDING','CONFIRMED') AND starts_at >= now()` (upcoming, not realized) |
| `noShowLostGrossKopecks` | `SUM(service_price_snapshot_kopecks)` WHERE `status='NO_SHOW'`, period by `no_show_at` |
| `noShowCount` | `COUNT(*)` — same as no-show-lost filter |

Daily timeline buckets use `DATE(completed_at AT TIME ZONE 'UTC')` so the booking
line aligns with the payment line on the same correct UTC day boundary.

## Payment-settlement (GMV) — `MoneyAggregation`

| Metric | SQL |
|---|---|
| `gmvKopecks` | `SUM(captured_amount_kopecks)` WHERE `status='CAPTURED'`, period by `captured_at` |
| `platformFeesKopecks` | `SUM(platform_fee_kopecks)` WHERE `status='CAPTURED'`, period by `captured_at` |
| `refundsKopecks` | `SUM(amount_kopecks)` FROM `refunds`-style rows WHERE `status='REFUNDED'`, period by `updated_at` |
| `netRevenueKopecks` | `platformFees − refunds` |
| `avgTransactionKopecks` | `gmv / COUNT(CAPTURED)`, 0 if none |

Daily timeline buckets use `DATE(captured_at AT TIME ZONE 'UTC')`.

## Payout settlement — `PayoutAnalyticsQueries`

The **only** source of paid / unpaid. Never `net − paidOut`.
`payouts.status ∈ ('PENDING','PROCESSING','SUCCEEDED','FAILED','CANCELLED')`.

| Metric | SQL |
|---|---|
| `masterPaidOutKopecks` | `SUM(net_amount_kopecks)` WHERE `status='SUCCEEDED'`, period by `processed_at` |
| `masterPendingPayoutKopecks` | `SUM(net_amount_kopecks)` WHERE `status IN ('PENDING','PROCESSING')` — current backlog, **not** period-scoped |

Offline = real `0` (no payout rows), never null.

## Top masters

Ranked by **realized gross** (booking-derived) so the leaderboard is populated in
both offline and online modes — a single `GROUP BY` over bookings. Payment GMV/fees
per master are merged in from a second single `GROUP BY` over payments (no N+1).
