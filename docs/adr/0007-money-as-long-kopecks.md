# 0007. Money as `Long` kopecks at storage boundary, `Int` rubles at API

Date: 2026-04-20
Status: Accepted

## Context

Three competing representations:

1. `BigDecimal` everywhere — most "by the book" but adds JSON serializer
   complexity (string vs number?), arithmetic ergonomics in Kotlin are
   poor, no real value at our scale.
2. `Int` kopecks — what we started with. `Int.MAX_VALUE` is 2 147 483 647
   kopecks ≈ 21 474 836.47 ₽ ≈ ~21.5 million rubles. Looks safe, except a
   single Premium gift card is 100 000 ₽; a year of agent commissions
   aggregated for a high-volume salon hits the ceiling fast.
3. `Long` kopecks — `Long.MAX_VALUE` ≈ 9.2 × 10^15 kopecks ≈ 92 trillion
   rubles. Headroom for the lifetime of the platform.

The audit on 2026-04-18 (`B-BE-H5`) found that `Int` overflow was a real
risk in `payments`, `refunds`, `payouts`, and any aggregate-by-master view.
The Premium master tier (deleted on 2026-04-27) had touched even more.

## Decision

- **Storage**: every money column is `BIGINT NOT NULL` (kopecks). Migrations
  V19/V20/V21/V22 widened all columns: 17 tables touched
  (`bookings.service_price_snapshot_kopecks`, `discount_amount_kopecks`,
  `gift_card_amount_kopecks`, `booking_services.price_kopecks`,
  `gift_cards.amount_kopecks`/`balance_kopecks`,
  `master_services.price_kopecks`, `promo_codes.discount_cap_kopecks`/
  `min_order_kopecks`, `promo_usages.discount_kopecks`,
  `service_packages.price_kopecks`, `service_variants.price_kopecks`,
  `salon_services.price_kopecks`, `salon_master_services.price_kopecks_override`,
  `client_packages.price`, `gift_card_usages.amount`, plus the obvious
  `payments`/`refunds`/`payouts` set).
- **JVM**: every entity field, DTO field, and method parameter is `Long`.
  No `Int` for money anywhere in `com.qleex.payments.*`,
  `com.qleex.bookings.*`, etc.
- **API**: outbound DTOs serialize money as `Int` rubles (kopecks ÷ 100,
  rounded), per the existing convention. The API never speaks kopecks.

## Consequences

**Easier:**
- Overflow is no longer a theoretical risk. Sum of every booking ever made
  on Qleex × 100 kopecks fits in `Long` with 13 orders of magnitude to
  spare.
- The conversion boundary is a single place per DTO — easy to audit.

**Harder:**
- The `Int` → `Long` migration was 4 commits across 56 files (V19 + V20 +
  V21 + V22, plus the entity/DTO ripples). Easy to miss one — `6860849`
  caught 6 leftover `Int` fields after a T-Bank API spec audit.
- DTOs that mix money (rubles `Int`) with id (`Long`) need careful field
  ordering in OpenAPI snapshots.

**Traded off:**
- We're not using `BigDecimal`. If we ever need fractional kopecks (we
  don't — kopeck is the indivisible unit per the ЦБ), we'd switch. Not
  worth the ergonomics cost today.

## Heuristic for new code

> Money in storage and code = `Long` kopecks.
> Money on the wire = `Int` rubles.
> Conversion = at the DTO mapper, never spread through the call chain.
