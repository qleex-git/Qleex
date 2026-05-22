# Database baseline + migration archaeology

Quick reference for "wait, why does V1 still have X?" questions about
legacy artefacts in the Flyway migration timeline.

## Rule: V1 is frozen

`V1__init.sql` is the byte-for-byte initial schema as it existed at the
launch of the Flyway baseline. Flyway validates a checksum over each
applied migration — retroactively editing V1 to "remove X" would force
every deployed instance to either re-baseline (operationally painful) or
fail boot (worse).

So when a feature is **removed** from the codebase, the corresponding
schema artefact stays in V1 + a later migration `DROP TABLE … CASCADE`s
it. Both forms appear in `ls db/migration/`.

## Removed entities still visible in V1

### subscriptions (premium master tier — removed 2026-04-27)

- **V1 visible:** `CREATE TABLE public.subscriptions (...)` +
  `CONSTRAINT subscriptions_plan_check` + `idx_subscriptions_master_status`.
- **V24:** `DROP INDEX IF EXISTS idx_subscriptions_master_status;`
  `DROP TABLE IF EXISTS public.subscriptions CASCADE;`
- **Why removed:** premium tier removed from codebase 2026-04-27 (commit
  `166365e`). `SubscriptionService`, enum types, `isPremiumMaster()`
  call-sites, the `/admin/analytics/subscriptions` endpoint, and
  `MasterProfileDto.premium` were all deleted. The platform exposes a
  single uniform tier.
- **Re-introduction path:** if a paid tier returns, it should be modelled
  from scratch (different table name, no FK to historical
  master_profiles). Do NOT re-use the legacy `subscriptions` table — it
  would conflict with V24's DROP on existing prod databases.

## Audit-2026-05-21 closure trail

Audit doc finding **L8** ("subscriptions remained in V1 dump") is closed
by this document. The intent of L8 was "future audits will re-find the
legacy table" — this doc is the answer (and the V24 header is the
operational answer).

## When to add a new section

A new entry belongs here when **all three** are true:
1. The codebase no longer references the entity.
2. A future audit (automated or human) would plausibly flag the
   V1-visible artefact as "unused / suspect".
3. There's no obvious upstream pointer in V1 itself.

Future candidates if dropped: master tags (V1 has `master_tags`), some
analytics_events properties, the booking_intents heritage. Add a section
per drop wave to keep the trail explicit.
