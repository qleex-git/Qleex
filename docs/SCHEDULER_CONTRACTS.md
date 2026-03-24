# Scheduler Contracts — Migration Control Document

> **Document type**: Execution control (binding for migration batches B2.1–B2.4)

## Governance rules

1. Migration batch **MUST** use contract values from this table, not ad-hoc configuration.
2. After migration, update **Current path** to `executor` and add evidence commit hash.
3. New schedulers **MUST** add an entry before merging.
4. Contract values (batchSize, lockLease, failureMode) may be adjusted during migration if justified — update this table in the same PR.

## Legend

| Column | Meaning |
|--------|---------|
| Current path | `executor` = ScheduledJobExecutor, `withLock` = lockService.withLock, `none` = no distributed lock |
| Target path | All jobs target `executor` |
| Migration batch | B2.1 (notification), B2.2 (retention), B2.3 (payment), B2.4 (lifecycle) |
| Confidence | HIGH = simple lock→executor swap, MEDIUM = batch logic restructure, LOW = payment/lifecycle risk |
| Evidence | Test required to certify correct migration |

---

## Notification / Reminder jobs (B2.1)

| Job | Lock Key | Current | Lease | Batch | Category | FailureMode | Idempotency | Confidence | Evidence |
|-----|----------|---------|-------|-------|----------|-------------|-------------|------------|----------|
| reminder-24h | reminder-24h | executor | 4min | 500 | NOTIFICATION | CONTINUE | reminder24hSentAt field | HIGH | S3.1 |
| reminder-1h | reminder-1h | executor | 4min | 500 | NOTIFICATION | CONTINUE | reminder1hSentAt field | HIGH | S3.1 |
| aftercare | aftercare | executor | 50s | 200 | NOTIFICATION | CONTINUE | aftercareSentAt field | HIGH | S3.1 |
| birthday-greeting | birthday-greeting | executor | 50min | 100 | NOTIFICATION | CONTINUE | Redis SETNX + year field | HIGH | S3.1 |
| daily-summary | daily-summary | executor | 4min | 100 | NOTIFICATION | CONTINUE | Redis SETNX per master+date | HIGH | S3.1 |
| rebook-reminders | rebook-reminders | executor | 30min | 200 | NOTIFICATION | CONTINUE | reminderSentAt field | HIGH | S3.1 |
| notification-delivery-retry | notification-delivery-retry | executor | 4min | 50 | NOTIFICATION | CONTINUE | delivery.status check | HIGH | S3.1 |
| abandoned-booking-notify | abandoned-booking | executor | 4min | 100 | LIFECYCLE | CONTINUE | notifiedAt field | HIGH | S3.2 |
| abandoned-booking-cleanup | abandoned-booking-cleanup | executor | 5min | 200 | RETENTION | FAIL_FAST | status=ABANDONED terminal | HIGH | S3.2 |

## Retention / Cleanup jobs (B2.2)

| Job | Lock Key | Current | Lease | Batch | Category | FailureMode | Idempotency | Confidence | Evidence |
|-----|----------|---------|-------|-------|----------|-------------|-------------|------------|----------|
| analytics-aggregation | analytics-aggregation | executor | 30min | — | ANALYTICS | FAIL_FAST | date-based cron idempotent | HIGH | S3.4 |
| account-deletion | account-deletion | executor | 30min | 50 | RETENTION | CONTINUE | status=DELETED terminal | HIGH | S3.4 (resolves TODO) |
| chat-retention | chat-retention | executor | 1h | 500 | RETENTION | FAIL_FAST | DELETE idempotent | HIGH | S3.4 |
| inbox-notification-expiry | inbox-notification-expiry | executor | 5min | 500 | RETENTION | FAIL_FAST | DELETE idempotent | HIGH | S3.3 (extracted from InboxNotificationService) |
| push-endpoint-expiry | push-endpoint-expiry | executor | 5min | 200 | RETENTION | FAIL_FAST | DELETE idempotent | HIGH | S3.3 (extracted from PushEndpointService) |
| gift-card-expiry | gift-card-expiry | executor | 10min | 200 | RETENTION | CONTINUE | expiresAt + status check | HIGH | S3.2 |
| package-expiry | package-expiry | executor | 10min | 200 | RETENTION | CONTINUE | expiresAt + status check | HIGH | S3.2 |
| data-retention | data-retention | executor | 1h | 1000 | RETENTION | FAIL_FAST | DELETE idempotent | HIGH | S3.4 |
| device-trust-expiration | device-trust-expiration | executor | 5min | 200 | RETENTION | FAIL_FAST | DELETE idempotent | HIGH | S3.2 |
| binding-expiration | binding-expiration | executor | 5min | 200 | RETENTION | FAIL_FAST | DELETE idempotent | HIGH | S3.2 |

## Payment / Reconciliation jobs (B2.3)

| Job | Lock Key | Current | Lease | Batch | Category | FailureMode | Idempotency | Confidence | Evidence |
|-----|----------|---------|-------|-------|----------|-------------|-------------|------------|----------|
| create-payment-retry | create-payment-retry | executor | 4min | 50 | PAYMENT | CONTINUE | status check (CREATING) + T-Bank idempotencyKey | MEDIUM | V1 |
| hold-expiry | hold-expiry | executor | 14min | 200 | PAYMENT | CONTINUE | FOR UPDATE + status check + captureIdempotencyKey | LOW | V3 |
| reconcile | reconcile | executor | 55min | 100 | PAYMENT | CONTINUE | status check vs provider (GetState idempotent) | LOW | V1 |
| refund-reconcile | refund-reconcile | executor | 4min | 50 | PAYMENT | CONTINUE | status check (idempotent update) | MEDIUM | V1 |
| reconfirmation-expiration | reconfirmation-expiration | executor | 5min | 100 | PAYMENT | FAIL_FAST | query-based (PENDING + expired), idempotent | HIGH | V2 |
| payout-process | payout-process | executor | 28min | 50 | PAYMENT | CONTINUE | status check (delegated to PayoutService) | LOW | V1 |
| payout-reconcile | payout-reconcile | executor | 4min | 50 | PAYMENT | CONTINUE | status check (delegated) | MEDIUM | V1 |
| webhook-processor | webhook-processor | withLock | 25s | 50 | PAYMENT | CONTINUE | processedAt field + state machine | MEDIUM | V4 (pending) |

## Lifecycle jobs (B2.4)

| Job | Lock Key | Current | Lease | Batch | Category | FailureMode | Idempotency | Confidence | Evidence |
|-----|----------|---------|-------|-------|----------|-------------|-------------|------------|----------|
| booking-lifecycle | booking-lifecycle | withLock | 4min | 200 | LIFECYCLE | CONTINUE | per-status checks | LOW | Golden test before/after |
| recurring-booking-gen | recurring-booking-gen | withLock | 9min | 100 | LIFECYCLE | CONTINUE | existsByRecurringBookingIdAndStartsAt | LOW | Golden test + GIST catch |
| waitlist-lifecycle | waitlist-lifecycle | withLock | 10min | 100 | LIFECYCLE | CONTINUE | status + distributed lock | LOW | Concurrent offer test |
| outbox-processor | — | none | 2min | 100 | GENERAL | CONTINUE | processedAt field | MEDIUM | Verify event delivery |

## Already migrated

| Job | Lock Key | Current | Lease | Category | Evidence |
|-----|----------|---------|-------|----------|----------|
| health-alert-evaluation | health-alert-evaluation | executor | 2min | ANALYTICS | AlertEvaluationSchedulerTest |
