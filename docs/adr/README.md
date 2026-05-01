# Architecture Decision Records

Short, immutable records of architectural decisions made during Qleex development.
One ADR per decision; future decisions that supersede it get a new ADR with a
`Supersedes:` link in the header.

## Format

Each ADR follows the [Michael Nygard short template](https://cognitect.com/blog/2011/11/15/documenting-architecture-decisions):

```
# NNNN. <Decision>

Date: YYYY-MM-DD
Status: Proposed | Accepted | Superseded by [NNNN](NNNN-...)

## Context
What's the situation that's forcing this decision?

## Decision
What did we decide?

## Consequences
What becomes easier? What becomes harder? What did we trade off?
```

## When to write an ADR

- A decision that's expensive to reverse (framework version, database engine,
  auth model, prod host).
- A decision that surprises a new contributor reading the code ("why two bots?",
  "why money as Long?", "why is X behind a feature flag?").
- A decision the team argued about — capture the argument so it doesn't recur.

Don't write an ADR for routine choices a senior dev would make the same way
without thought (folder layout, lint rule, library swap that's commodity).

## Index

| # | Title | Status |
|---|-------|--------|
| [0001](0001-spring-boot-4-kotlin-2-1.md) | Spring Boot 4 + Kotlin 2.1 + JVM 23 | Accepted |
| [0002](0002-postgres-18-flyway.md) | PostgreSQL 18 + Flyway forward-only migrations | Accepted |
| [0003](0003-jwt-auth-with-refresh-rotation.md) | JWT access tokens + DB-stored refresh rotation | Accepted |
| [0004](0004-yandex-cloud-as-prod-host.md) | Yandex Cloud as primary prod host | Accepted |
| [0005](0005-dual-telegram-bots.md) | Two Telegram bots (client + master) | Accepted |
| [0006](0006-payments-off-by-default-feature-flag.md) | Payments behind a feature flag | Accepted |
| [0007](0007-money-as-long-kopecks.md) | Money as `Long` kopecks at storage boundary | Accepted |
| [0008](0008-audit-hash-chain-with-rls.md) | Tamper-evident audit log via SHA-256 chain + RLS | Accepted |
| [0009](0009-scheduled-job-executor.md) | Centralized `ScheduledJobExecutor` for every cron | Accepted |
| [0010](0010-feature-flag-abstraction.md) | `FeatureFlagService` abstraction (env now, Unleash later) | Accepted |
