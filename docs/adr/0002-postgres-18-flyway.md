# 0002. PostgreSQL 18 + Flyway forward-only migrations

Date: 2026-03-23
Status: Accepted

## Context

We needed a single durable store for users, bookings, payments, audit. The
choices:

- Postgres vs MySQL: Postgres has GIST/btree_gist (we use it for booking
  overlap exclusion), JSONB (audit metadata), partial indexes, `EXCLUDE`
  constraints, RLS. MySQL has none of those at the same maturity.
- Postgres 16 (LTS) vs 17 vs 18: 18 has noticeable autovacuum + parallel
  query improvements; we don't need 16's longer support window because we're
  on managed Yandex Cloud Managed Postgres.
- Flyway vs Liquibase: Flyway forward-only matches our "every migration is a
  versioned file" mental model; Liquibase XML/changeset abstraction would be
  overkill.

## Decision

PostgreSQL 18 (managed via Yandex Cloud) + Flyway 11 (Boot 4 BOM).

- Migrations live in `src/main/resources/db/migration/` as `V{N}__{desc}.sql`.
- Forward-only — no `repeatable` migrations, no `undo`. Rollback = a new
  forward migration. Pre-prod squash is allowed (tracked in
  `prod-migration-squash.md`).
- Enums stored as `TEXT` with `CHECK` constraints, not native PG enums —
  compatible with `@Enumerated(EnumType.STRING)` and trivial to extend.
- Booking double-write blocked at the DB layer:
  `EXCLUDE USING GIST (master_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&) WHERE status != 'CANCELLED'`.

## Consequences

**Easier:**
- Schema is the source of truth; migrations are diffable in PRs.
- DB-enforced overlap exclusion means application bugs can't double-book.
- RLS on `audit_events` (V25) gives tamper-evidence at the engine level.

**Harder:**
- Long-running migrations on big tables need `CONCURRENTLY` and have to be
  thought about (V26 dropped a redundant index `CONCURRENTLY`; V25 had to
  guard the inline backfill against table-lock duration).
- Forward-only means a buggy migration shipped to prod stays in history.
  Mitigation: test every migration against a copy of prod schema in CI.

**Traded off:**
- We don't get cross-db portability. We're committed to Postgres.
