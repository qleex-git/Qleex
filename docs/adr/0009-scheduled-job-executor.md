# 0009. Centralized `ScheduledJobExecutor` for every cron

Date: 2026-04-30
Status: Accepted

## Context

We run ~33 scheduled jobs across the codebase: payment reconciliation,
notification reminders, gift-card expiry, retention cleanup, audit chain
seal/verify, profile-deletion finalize, etc.

Before W3.9 part 1, each job was a plain `@Scheduled` method. Three
recurring problems:

1. **Multi-pod safety**. Two pods firing the same cron at the same minute
   would race. Some jobs idempotency-protected themselves (Outbox); others
   didn't.
2. **Observability**. "Did the daily summary run today? How long did it
   take? Did it fail?" required `grep` over pod logs. No central place to
   see all 33 schedulers' last-run state.
3. **Ad-hoc lock semantics**. Jobs that needed mutex used
   `SchedulerLockService.withLock(name, lease)` directly; the wiring varied
   per job.

## Decision

`com.qleex.common.scheduling.ScheduledJobExecutor` is the single entry point
every `@Scheduled` job uses:

```kotlin
@Scheduled(cron = "0 30 3 * * *")
fun finalizeExpiredDeletions() {
    executor.execute(
        JobConfig(
            name = "profile-deletion-finalizer",
            lockLease = Duration.ofMinutes(15),
            jobCategory = JobCategory.LIFECYCLE,
            failureMode = FailureMode.CONTINUE_PER_ITEM,
        ),
    ) {
        // work
    }
}
```

What the executor provides:

- **Singleton lock** via `SchedulerLockService.withLock(name, lease)`. Two
  pods firing at the same minute: one runs, the other gets `JobResult.Skipped("lock_held")`.
- **Metrics**: `job.started{job, category}`, `job.completed`, `job.failed`,
  `job.skipped` counters; `job.duration` timer.
- **Overrun warnings**: log if elapsed > `maxRunDuration` (or > `lockLease`
  for singleton jobs).
- **Registry**: every execution lands in `SchedulerRegistry`, a
  ConcurrentHashMap snapshot exposed at `GET /actuator/schedulers`. On-call
  can read `last-run-at`, `last-duration-ms`, `last-outcome`, run/completed/
  failed/skipped counts in one HTTP call.
- **Declarative metadata** (`JobCategory`, `FailureMode`, `batchSize`) — not
  enforced at runtime, surfaced in `docs/SCHEDULER_CONTRACTS.md` for audit
  classification.

W3.9 part 1 (`5f27eec`) introduced the registry + endpoint. The follow-up
`a745b8f` wired the last two stragglers (`AuditChainHealthGauge`,
`ProfileDeletionFinalizer`). All 33 schedulers now flow through the
executor.

## Consequences

**Easier:**
- Every new `@Scheduled` is two extra lines (the `executor.execute(JobConfig(...))` wrapper).
- "Which pod is running the daily summary right now?" is answered by the
  registry.
- Lock-held skips show up as a counter — alarming on stale locks is
  trivial.

**Harder:**
- One more dependency to inject in every scheduler (`ScheduledJobExecutor`).
- `failureMode = CONTINUE_PER_ITEM` is declarative, not enforced — the
  caller still owns the per-item try/catch. We considered enforcing it via
  a `forEach` adapter; the per-job control we'd lose wasn't worth it.

**Traded off:**
- We could have used Spring's `TaskScheduler` directly with custom
  decorators. Wrapping `@Scheduled` keeps the cron syntax in the method
  annotation and the metadata where it belongs.
