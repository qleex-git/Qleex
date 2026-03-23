# Prior-Work Certification Ledger

> **Document type**: Execution control (binding for refactor program)
> **Created**: Session 1 (B0.1 + BR.1)

## Governance rules

1. **Downstream batch MUST NOT** build on a REWRITE-classified component without first checking that its owning batch has resolved the issue (Status = CLOSED).
2. **CERTIFY → REWRITE upgrade**: if evidence gathering in the owning batch reveals deficiencies, reclassify immediately and update blocking status.
3. **REWRITE → CERTIFY downgrade**: only with passing test evidence (commit hash required).
4. **Updates**: each item is updated when its owning batch completes — set Status to CLOSED, add Evidence (commit hash).
5. **Staleness check**: at the start of each session that depends on an OPEN item, verify the item's classification is still accurate.

---

## Certification ledger

| ID | Component | Classification | Rationale | Blocking? | Owner Batch | Evidence Required | Status | Evidence |
|----|-----------|---------------|-----------|-----------|-------------|-------------------|--------|----------|
| PW-01 | ScheduledJobExecutor | CERTIFY | Exists with correct design (lock, metrics, sealed JobResult). Needs extension: 5→10 fields in JobConfig | No — extension is additive | B0.2 | Extended JobConfig + 10 certification tests | OPEN | — |
| PW-02 | Scheduler migration (29 jobs) | REWRITE | 1/30 on executor (AlertEvaluation), 14 on lockService.withLock, 15 no lock | **Yes** — blocks B6.* (decomposition needs stable scheduler contracts) | B2.1–B2.4 | All 30 on executor, per-job test | OPEN | — |
| PW-03 | BookingLifecyclePolicy | CERTIFY | Pure Kotlin, transition matrix (6 transitions), actor validation, sealed TransitionResult | No — but B6.2 depends on exhaustive tests | BR.2 | Exhaustive tests: all allowed + rejected + idempotent transitions | OPEN | — |
| PW-04 | PaymentLifecyclePolicy | CERTIFY | Pure Kotlin, canCapture/canVoid/canRefund, resolveTerminalAction | No — but B6.6 depends on exhaustive tests | BR.2 | Exhaustive state tests per status | OPEN | — |
| PW-05 | ArchitectureTest | CERTIFY | 2 active rules (policy isolation, no @Transactional on controllers), 1 commented (false positives) | No | B7.2 | Extended to 8+ rules | OPEN | — |
| PW-06 | ConfigurationProperties (21 classes) | REWRITE | 0/21 with @Validated. No startup-time config validation | **Yes** — blocks config safety | B3.1+B3.2 | All domain-critical have @Validated + constraints | OPEN | — |
| PW-07 | JwtService startup guard | REWRITE | No @PostConstruct; lazy key init → error surfaces only at first auth request, not startup | **Yes** — security risk in prod | BR.2 | @PostConstruct validates secret length ≥32 bytes | OPEN | — |
| PW-08 | OtpCodeService constant-time | REWRITE | Uses `==` on SHA-256 hashes (not constant-time). Mitigated by rate limit (5 attempts + 3 req/10min) | No — mitigated, but fix is cheap | BR.2 | `MessageDigest.isEqual()` + timing test | OPEN | — |
| PW-09 | RateLimitFilter gift card | CERTIFY | Gift card check: 5/min via Bucket4j ✓, taxonomy: 10 categories | No | BR.2 | Explicit test: 6th request → 429 | OPEN | — |
| PW-10 | GiftCardController auth | CERTIFY | `@AuthenticationPrincipal` on all endpoints ✓, rate limit via filter ✓ | No | — | Already passing via existing auth tests | CLOSED | Existing tests |
| PW-11 | RecurringBookingService GIST | CERTIFY | `DataIntegrityViolationException` catch → `skipAndAdvance()` ✓ | No | BR.2 | Concurrent generation test: one CREATED, one SKIPPED | OPEN | — |
| PW-12 | CreatePaymentRetryScheduler | CERTIFY | 23h expiry window → payment FAILED. No maxRetries counter, but timeout is sufficient for all realistic scenarios | No | — | Acceptable as-is | CLOSED | 23h expiry covers all cases |
| PW-13 | AdminController boundaries | REWRITE | 6 repository imports, 3 @Transactional methods — direct layer violation | **Yes** — blocks boundary cleanup | B4.1 | 0 repos, 0 @Transactional, delegates to 4 domain services | OPEN | — |
| PW-14 | BookingService decomposition | REWRITE | 1437 lines, 33 dependencies, 14 domain concerns in one class | **Yes** — primary decomposition target | B6.1–B6.7 | <400 lines, ~8 dependencies | OPEN | — |
