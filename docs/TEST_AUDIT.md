# Backend Test Audit

> **Document type**: Execution control
> **Created**: Session 13 (BT.1)

## Suite overview

- **228 test files**, 2390 test methods, ~48K lines
- **115 Mockito-based** unit tests (fast, isolated)
- **~5 integration tests** (@Tag("integration"), Testcontainers)
- **23 @WebMvcTest** controller tests

## Duplicate builder extraction policy

| Builder | Files duplicated | Decision | Rationale |
|---------|-----------------|----------|-----------|
| `testMasterProfile()` | 12+ | **EXTRACT** | Identical boring defaults, no scenario-specific logic |
| `testMasterService()` | 12+ | **EXTRACT** | Always paired with profile, stable defaults |
| `testBooking()` | 8+ | **EXTRACT** | Core entity, standard PENDING/time defaults |
| `testPayment()` | 4+ | **EXTRACT** | Stable payment defaults |
| `setId(entity, id)` | 15+ | **EXTRACT** | Reflection duplication, add error handling + superclass support |
| `testSeries()` | 2 | **KEEP LOCAL** | Recurring-specific, niche defaults tied to test scenarios |
| `testBookingInState()` | 1 | **KEEP LOCAL** | Contract test helper, scenario-specific lifecycle walking |
| `testEntry()` | 2 | **KEEP LOCAL** | Waitlist-specific, few usages |

## Factory contract requirements

Each shared builder must:
- Produce valid, coherent domain objects (relationships consistent)
- Have explicit, documented default semantics
- Allow all parameters to be overridden
- Not encode scenario-specific business logic (that belongs in test methods)

## Fixture structure

Domain-separated files in `src/test/kotlin/com/qleex/fixtures/`:
- `MasterTestFixtures.kt` — masterProfile, masterService
- `BookingTestFixtures.kt` — booking
- `PaymentTestFixtures.kt` — payment
- `TestIdHelper.kt` — setId with error handling

## Integration test gap

- Only ~5 @Tag("integration") tests
- Good: covers double-booking (GIST), slot availability, outbox processing
- Gap: no integration test for payment lifecycle with real DB
- Gap: no integration test for cascade deletion (account deletion)
- Recommendation: defer integration test expansion to post-launch

## Large file observations

| File | Lines | Methods | Assessment |
|------|-------|---------|------------|
| BookingServiceTest.kt | 1656 | 92 | Large but domain-dense — **KEEP** split by concern already done |
| MasterProfileServiceTest.kt | 1492 | — | Post-extraction should be smaller — verify |
| PaymentServiceTest.kt | 969 | — | Reasonable for payment complexity |
| BookingServiceMultiServiceTest.kt | 700 | — | Separate concern (multi-service bundles) — KEEP |
| BookingSafetyNetsTest.kt | 604 | — | Safety net scenarios — KEEP |

---

## Coverage snapshot — 2026-06-25 (structural)

> **No coverage tool is wired** — `build.gradle.kts` has neither Kover nor JaCoCo, so there is
> no objective line-coverage gate. The figures below are structural (source↔test class mapping +
> reference-grep + targeted reads). The full suite OOMs, so CI should split the test JVM before a
> real report can be produced. **Recommended infra fix:** add the `org.jetbrains.kotlinx.kover`
> plugin + wire `koverXmlReport`.

- **1331** source `.kt` (214 `*Service`, 87 `*Controller`, 26 `*Handler`, 43 schedulers/jobs) vs
  **537** test `.kt`. **156/214 services (73%)** have a direct `*ServiceTest`; the core domain
  (auth/OTP, booking state machine, payment capture/refund-deposit, finance/tax/payroll/inventory
  money math, outbox payload-id correctness, Postbox webhook HMAC) is well covered, much of it in
  the `src/test/.../integration/` real-Postgres tree (invisible to a naive name-diff).

### Highest-risk confirmed gaps (zero references — verified by reading)

| Area | Class | Why it matters |
|---|---|---|
| money | `payments/PaymentRefundService` (`refundPayment`) | only `refundDeposit` tested; the **over-refund / double-refund guard** is unexercised |
| money | `payments/PaymentFeeCalculator` (promo branch) | sign-sensitive negative-fee subsidy math never run (no discount test) |
| money | `bookings/BookingFundingReversalService` | refund-vs-capture routing + gift-card/package/promo restore — always mocked |
| security | `auth/oauth/{Google,Apple}OAuthService.verifyIdToken` | the entire OAuth JWKS/audience/nonce boundary never executes (flag-off, flag-flippable) |
| security | `security/YandexSmartCaptchaService` | prod-default captcha; **fail-closed** branch unverified |
| data-loss | all 7 retention policies + `retention/RetentionScheduler` | bulk `DELETE WHERE ts < cutoff` on PII/security tables — a `<`↔`<=` slip silently deletes live data |
| outbox | `calendarsync/CalendarPushEventHandler` | reads ids from payload — exact shape of the past CRITICAL outbox bug; no regression test |
| security | `payments/webhook/WebhookController` (T-Bank) | HMAC algo tested, but its **enforcement at the HTTP edge** is not |
| integrity | `salons/{SalonBookingService,CrossMasterRecoveryService,…}` | cross-tenant 404 guard + recovery bucketing unverified |

### Suggested backlog (priority order)
1. `PaymentRefundServiceTest` (over-refund rejected, double-refund accumulation). 2. `PaymentFeeCalculatorTest`
(promo negative-fee). 3. `{Google,Apple}OAuthServiceTest` (JWKS reject matrix). 4. Retention-policy tests
(cutoff boundary, one per policy) + `RetentionSchedulerTest` (per-policy failure isolation). 5.
`BookingFundingReversalServiceTest`. 6. `YandexSmartCaptchaServiceTest` (fail-closed). 7.
`CalendarPushEventHandlerTest` (payload-not-outbox-id). 8. `WebhookControllerTest` (T-Bank signature reject).
9. Salon-domain tests. 10. `InventoryDeductionService` real-PG idempotency.

> Frontend counterpart (qleex-web): 51% file-level co-located tests; biggest gaps = the entire
> `lib/api` typed client (0 tests, highest blast radius), 18 untested + 14 falsely-tested mutation
> hooks (the stale-UI surface), and booking step/detail leaf components. No `@vitest/coverage-v8`
> installed. See the qleex-web coverage notes.
