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
