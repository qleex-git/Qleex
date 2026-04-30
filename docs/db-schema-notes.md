# Database Schema Notes

> Companion to the SQL audit fixes in V27 and V28 (W3.7-followup).
> Documents drift between the V1 squash baseline and the current
> migration chain — none of these need a migration today, but they
> matter for DR / staging / new-developer onboarding.

## V1 squash drift

V1__init.sql is a squash of the original V1-V82 migrations performed
2026-03-25 (commit `6afd4b8`) before any prod deploy. The squash is
NOT regenerated when subsequent migrations alter types or constraints
— Flyway only requires V1 to be a valid starting point for a fresh
DB, not a current snapshot of the schema.

Any tooling that reads V1 to "see what the schema looks like" will
see the OLD types. Always cross-reference V1 with the post-V1
migrations applied on top.

### Type drift in V1 (corrected by post-V1 migrations)

| Column                                 | V1 says   | Actually (after Flyway full apply) | Fixed by |
|----------------------------------------|-----------|-------------------------------------|----------|
| All `*_kopecks` money columns          | INTEGER   | BIGINT                              | V19, V20, V21 |
| `salons.geo_updated_at`                | TIMESTAMP | TIMESTAMP WITH TIME ZONE            | V23 |
| `user_saved_addresses.created_at`      | TIMESTAMP | TIMESTAMP WITH TIME ZONE            | V23 |
| `user_saved_addresses.updated_at`      | TIMESTAMP | TIMESTAMP WITH TIME ZONE            | V23 |
| `bookings.gift_card_amount_kopecks`    | nullable  | NOT NULL                            | V27 |

### Tables in V1 that are dropped by later migrations

| Table          | Dropped by | Reason |
|----------------|------------|--------|
| `subscriptions`| V24        | Premium master tier removed 2026-04-27 |

A schema-only restore from `pg_dump` of a current production database
will reflect the FULL migration chain, not the V1 squash. The
discrepancy only matters when:

- Reading V1 directly as documentation.
- Restoring a "V1-only" snapshot (don't do this — always restore the
  full chain via Flyway replay).
- Onboarding a new developer who reads V1 expecting the current state.

### When to re-squash

Re-squashing V1 to absorb V2-V28 makes the documentation match
reality and shrinks the migration count. Trade-off: the resulting
checksum changes for V1, requiring `flyway repair` on every deployed
environment. Plan as a one-shot operation during a maintenance window
just before public launch — pre-launch is the only safe time to break
the V1 checksum.

## V26 — `seq_num` index direction

`idx_audit_events_seq_num` is `(seq_num DESC)`. Postgres scans an
index in either direction, so the same index serves:

- The trigger's `ORDER BY seq_num DESC LIMIT 1` head-scan (forward
  scan, returns top of index).
- AuditRepository.findTamperedEvents' `ORDER BY seq_num ASC` window
  function (backward scan).

Single index, both query patterns. The DESC direction is documented
here because someone reading V26 might assume an ASC-only need and
add a redundant ASC index later.

## V25/V26 + cluster failover

The audit hash chain serialises inserts via
`pg_advisory_xact_lock(9001001)`. Advisory locks are connection-scoped,
not cluster-wide. Yandex Managed PostgreSQL failover (replica
promotion) re-creates the lock state on the new primary; an in-flight
INSERT on the old primary that committed but had not yet replicated
to the promoted replica creates a chain fork.

V26 added `seq_num BIGINT GENERATED ALWAYS AS IDENTITY`. Each row's
seq_num comes from the local sequence; after failover, the new
primary's sequence value reflects only the rows it already
replicated. If un-replicated rows existed on the old primary, the new
primary's IDENTITY can re-issue the same seq_num — the `UNIQUE`
constraint on `seq_num` rejects this at INSERT time, so the duplicate
never lands. The chain fork manifests as a verifier-detected mismatch
(the `prev_hash` in the new row points to a hash that doesn't match
the previous row's `current_hash`).

See [docs/runbooks/audit-chain-failover.md](runbooks/audit-chain-failover.md)
for the recovery procedure.

A cluster-aware lock service (Zookeeper / Etcd / Yandex Lock) would
remove the failover hazard entirely. Tracked as Phase 3 HA work — not
required at single-VM MVP scale.
