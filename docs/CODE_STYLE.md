# Code Style Guide — Qleex Backend

## Architecture Layers

```
Controller (transport)
  ↓
ApplicationService / CommandHandler (use-case orchestration, TX boundaries)
  ↓
QueryService / Assembler (read composition, DTO assembly)
  ↓
DomainPolicy (pure business rules, eligibility — no I/O)
  ↓
Repository (persistence only, no business semantics)
  ↓
Entity / ValueObject / Enum
```

## Naming

| Layer | Pattern | Example |
|-------|---------|---------|
| Command orchestration | `*CommandService` or `*Service` | `BookingService` |
| Query/read composition | `*QueryService` or `*Queries` | `BookingQueries` |
| Pure domain rules | `*Policy` | `BookingLifecyclePolicy` |
| DTO assembly | `*Assembler` | `BookingDtoAssembler` |
| External adapter | `*ProviderPort` | `TBankPaymentProviderPort` |
| Scheduler trigger | `*Scheduler` | `ReminderScheduler` |
| Config | `*Properties` | `BookingPoliciesProperties` |

## Documentation Rules

- **KDoc required** on cross-domain public methods — document **why**, not **what**
- **Security-critical code** — mandatory rationale comment
- **TransactionTemplate** — mandatory phase documentation
- **DTOs and controllers** — do NOT document (OpenAPI serves as docs)
- **Commented-out code** — delete it, don't comment it
- **TODO format**: `TODO(owner, YYYY-MM-DD): description — removal condition`

## Key Conventions

- All controllers return `ResponseEntity<ApiResponse<T>>`
- `@AuthenticationPrincipal User user` for current user in secured endpoints
- `@PreAuthorize("hasRole('MASTER')")` for role-restricted endpoints
- Prices stored in kopecks (DB), exposed in rubles (API)
- Jackson 3.x: dates serialize as ISO-8601 strings
- Boolean fields `isActive` → Jackson serializes as `active`
