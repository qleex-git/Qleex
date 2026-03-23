# Command Contract Template

> **Document type**: Design guidance (advisory)
> **Used by**: Stream 6 (domain decomposition) — each extracted command method fills this template.

This is a **decision framework**, not a fixed sequence. Each section forces an explicit choice.
Leaving a section blank is not allowed — write "N/A: {reason}" if the section does not apply.

---

## Command: `{ServiceName}.{methodName}`

### Intent

What does this command do? One sentence.

### Actor

Who can invoke: `CLIENT` | `MASTER` | `SYSTEM` | `ADMIN`

### Preconditions

What must be true before execution? Entity exists, ownership check, status check, time window.

### Policy check

Which `*Policy` class validates the transition? What sealed result is expected?

If no policy check needed: "N/A: creation flow — no prior state to validate."

### Concurrency / Lock

Choose one and justify:

- **Distributed lock**: key pattern, lease duration, why needed
- **Optimistic lock** (`@Version`): entity field, retry strategy
- **Pessimistic lock** (`SELECT FOR UPDATE`): which row, why pessimistic
- **DB unique constraint**: which constraint prevents duplicates
- **No lock**: state why (e.g., "single-row update protected by status precondition + idempotent return")

Locks are **not default**. Justify if used. Unjustified locks add contention.

### Transaction boundary

Who owns `@Transactional`? This service or caller?

Single TX or multi-TX with outbox relay?

### Mutation steps

Ordered list of state changes **within the TX boundary**:

1. ...
2. ...

### Side effects (within TX)

For each category, state what happens or "none":

| Category | Action | Atomic with mutation? |
|----------|--------|-----------------------|
| Payment | capture / void / refund / create / none | |
| Promo | consume / restore / none | |
| Gift card | reserve / release / none | |
| Package session | decrement / restore / none | |

**Ordering constraints**: which side effects must succeed atomically vs. can be retried eventually?

### Outbox event

Event type emitted (e.g., `BOOKING_CONFIRMED`). If none: "N/A: {reason}".

### Audit

`AuditEventType` logged. Actor captured (userId, role).

### Metrics

Counter / timer / gauge emitted. Naming: `{domain}.{action}.{result}` (e.g., `booking.confirm.success`).

### Idempotency

| Aspect | Value |
|--------|-------|
| Strategy | status check (AlreadyInState) / unique constraint / idempotency key / sent_at guard |
| Check point | before lock / before mutation / after mutation |
| Duplicate behavior | silent return / 409 / logged skip |

### Compensation / Reconciliation

If mutation succeeds but a side effect fails:

| Failure point | Consequence | Recovery |
|--------------|-------------|----------|
| Before mutation | No state change | Retry safe |
| After mutation, before payment | Orphaned booking state | `{scheduler}` picks up |
| Provider timeout after success | Idempotency key prevents duplicate charge | Reconciliation scheduler |
| Outbox emit failed | Event lost | TX rollback (same TX) |
