# Prior-Work Certification Ledger

> **Document type**: Execution control (binding for refactor program)
> **Created**: Session 1 (B0.1 + BR.1)
> **Last updated**: Session 2 (B0.2 + BR.2)

## Governance rules

1. **Downstream batch MUST NOT** build on a REWRITE-classified component without first checking that its owning batch has resolved the issue (Status = CLOSED).
2. **CERTIFY → REWRITE upgrade**: if evidence gathering in the owning batch reveals deficiencies, reclassify immediately and update blocking status.
3. **REWRITE → CERTIFY downgrade**: only with passing test evidence (commit hash required).
4. **Updates**: each item is updated when its owning batch completes — set Status to CLOSED, add Evidence (commit hash).
5. **Staleness check**: at the start of each session that depends on an OPEN item, verify the item's classification is still accurate.

## Evidence tiers

| Tier | Meaning |
|------|---------|
| **Certified by existing tests** | No code changes needed — existing tests already cover the contract |
| **Certified after new targeted test** | New test added to prove specific behavior |
| **Rewritten and certified** | Code changed + tests verify new behavior |
| **Partially certified** | Unit/mock path tested, but DB/integration gap remains — documented |

---

## Certification ledger

| ID | Component | Classification | Rationale | Blocking? | Owner Batch | Evidence Required | Status | Evidence |
|----|-----------|---------------|-----------|-----------|-------------|-------------------|--------|----------|
| PW-01 | ScheduledJobExecutor | CERTIFY | Extended to 8 fields. Runtime: maxRunDuration warning, lease-overrun logging, category metrics. Declarative: failureMode, batchSize | No | B0.2 | Extended JobConfig + 12 certification tests | CLOSED | 6aefdcf — ScheduledJobExecutorTest (12 tests) |
| PW-02 | Scheduler migration (31 jobs) | REWRITE | All 31 jobs on executor. Service-hosted schedulers extracted (S3.3). OutboxProcessor extracted to OutboxProcessingService (V6) | No | B2.1–B2.4 | All on executor, SCHEDULER_CONTRACTS.md updated | CLOSED | S3 (7778ce2–0cd0223) + S4 (66646db–5743948) |
| PW-03 | BookingLifecyclePolicy | CERTIFY | Pure Kotlin, all 6 transitions + rejection + idempotency (AlreadyInState) tested | No | BR.2 | Exhaustive tests | CLOSED | Certified by existing tests — BookingLifecyclePolicyTest |
| PW-04 | PaymentLifecyclePolicy | CERTIFY | Pure Kotlin, canCapture/canVoid/canRefund/resolveTerminalAction all tested per status | No | BR.2 | Exhaustive state tests | CLOSED | Certified by existing tests — PaymentLifecyclePolicyTest |
| PW-05 | ArchitectureTest | CERTIFY | 2 rules + real negative fixture test proves rule catches violations | No | BR.2 | Negative certification | CLOSED | Session 2 — FakePolicyWithRepoImport fixture + assertThrows |
| PW-06 | ConfigurationProperties (21 classes) | REWRITE | All 21 have @Validated. Unconditional numeric/range constraints enforced. Feature-conditional configs (OAuth, Telegram, Senders) rely on bean wiring + @PostConstruct | No | B3.1+B3.2 | @Validated + constraints | CLOSED (documented exceptions) | S5 (eb0a580) + S6 (dbd081e) |
| PW-07 | JwtService startup guard | REWRITE | @PostConstruct added: Base64 validation (all profiles) + length ≥43 (non-insecure profiles) | No | BR.2 | Profile-based validation tests | CLOSED | 65b9506 — JwtServiceTest (4 new startup tests) |
| PW-08 | OtpCodeService constant-time | REWRITE | MessageDigest.isEqual() replaces == on SHA-256 hashes | No | BR.2 | Existing OTP tests pass (behavioral equivalence) | CLOSED | 65b9506 — drop-in replacement, existing tests green |
| PW-09 | RateLimitFilter gift card | CERTIFY | Explicit test: POST /app/gift-cards/check → 429 on 6th request | No | BR.2 | Endpoint-specific rate limit test | CLOSED | Session 2 — RateLimitFilterTest gift card 429 test |
| PW-10 | GiftCardController auth | CERTIFY | @AuthenticationPrincipal on all endpoints ✓, rate limit via filter ✓ | No | — | Already passing | CLOSED | Existing tests |
| PW-11 | RecurringBookingService GIST | CERTIFY | DataIntegrityViolationException catch → skipAndAdvance ✓ | No | BR.2 | Catch-path test | PARTIALLY_CERTIFIED | Session 2 — unit test mocks GIST violation → skipAndAdvance. **Gap**: DB-backed concurrent test deferred to integration suite |
| PW-12 | CreatePaymentRetryScheduler | CERTIFY | 23h expiry → FAILED. Timeout sufficient | No | — | Acceptable as-is | CLOSED | 23h expiry covers all cases |
| PW-13 | AdminController boundaries | REWRITE | 0 repos, 0 @Transactional. 6 admin services (command/query split). ArchUnit rule enforces. | No | B4.1 | Controller→service delegation verified | CLOSED | S7 (afa6559) |
| PW-14 | BookingService decomposition | REWRITE | 1437→313 lines. Extracted: BookingQueryService, BookingReadEnrichmentService, BookingLifecycleCommandService, RescheduleCommandService, TipCommandService, SlotAvailabilityService | No | B6.1–B6.4 | <400 lines achieved | CLOSED | S9 (cbcd28a) + S10 (6e837b1) + S11 (f8d1b08) |

---

## Gate status: Stream 6 unlock

**BR.2 complete**: 10 CLOSED + 1 PARTIALLY_CERTIFIED + 3 OPEN (PW-02, PW-06, PW-13, PW-14 — owned by later batches, not BR.2 scope).

PW-11 gap (DB concurrent test) does not block Stream 6: the catch-path is unit-tested, and the GIST constraint is a DB-level safety net independent of application code.

**Gate passes.**
