# Flyway migration squash

## Re-squash 2026-07-24 — V1..V92 → V1__baseline (latest)

The 2026-06-08 squash (below) collapsed the first V1..V82 into a baseline; since
then V2..V92 delta migrations accumulated on top. This re-squash folds the whole
chain (former `V1__baseline` + V2..V92, 91 files) into a single fresh
`V1__baseline.sql` again. Prod is still un-bootstrapped (Offline Settlement Mode,
no real users) so a fresh baseline applies cleanly; any dev/CI DB with old
history must be wiped (different V1 checksum — `flyway repair` won't reconcile).

New schema in this baseline vs the 2026-06-08 one includes: salon separate
calendars + personal-calendar anti-double-booking EXCLUDE (5th gist constraint),
cyclic schedules (master + salon-master), salon resources, client blocks,
master credentials, referrals, slot-step / slot-type, client-import phase 3,
schedule validity/updated_at. **Next migration continues at V2.**

Regenerated with the exact recipe in "How to regenerate" below (same as
`~/qleex-db-backups/RESET-PLAN.md` Phase A). Verification performed
(all apples-to-apples, 2026-07-24):

- All 91 migrations apply in version order against fresh PostGIS 18-3.6 — 0 errors.
- **Parity diff** — DB from the new baseline `pg_dump`-matches a DB from the full
  V1..V92 chain: only 6 residual lines, all 3 cosmetic `= ANY(ARRAY[...])` CHECK
  re-serializations (semantically identical). Zero real schema drift.
- **Real Flyway engine** (`flyway/flyway:11` docker) applies the committed file to
  a fresh DB in one migration → `flyway_schema_history` at v1, success — the exact
  prod path. Flyway-built schema == chain schema modulo its own bookkeeping table.
- Object parity: 118 base tables, 525 indexes, **5** `EXCLUDE USING gist`, 3 audit
  triggers, 56 seed INSERTs (landmarks 43, legal_documents 9, audit anchors 4).
- `./gradlew test` NOT run this pass — the workstation had ~320 MB free (suite
  needs 2 GB heap + Testcontainers). The real-Flyway-engine apply above is the
  targeted substitute for the squash; run the suite before the prod wipe (Phase
  C.1 local rehearsal) when memory allows.

---

# Flyway migration squash — V1–V82 → V1__baseline (2026-06-08)

## What happened

The 82 historical Flyway migrations (90 files incl. `.sql.conf` companions,
V1…V82) were collapsed into a single `src/main/resources/db/migration/V1__baseline.sql`.
The prod DB had no real users yet (wipeable), so backward-compatibility with
existing `flyway_schema_history` checksums was not required.

`V1__baseline.sql` is a `pg_dump` snapshot (schema + seed/reference data) of a
fresh PostgreSQL 18 + PostGIS 3.6 database with all 82 migrations applied.

## New migrations continue at **V2**

The baseline is version **V1** and encapsulates everything through the former
V82. The migration history is restarted cleanly: new schema changes are added
as **V2+**. This is safe because every target DB is fresh (prod was never
bootstrapped; dev/CI DBs with old history are wiped — see the constraint at the
bottom), so there is no `flyway_schema_history` row to collide with. The old
V2–V82 `.sql` files are gone; only their effect lives on inside `V1__baseline`.

Note: the pre-squash version numbers referenced across older docs/code/git
(e.g. "V25 audit hash-chain", "V73 FK indexes") are **historical** — they point
at migrations that no longer exist as files. A new `V2`, `V3`… is the live
sequence going forward.

## What the baseline contains (verified)

- 4 extensions: `btree_gist`, `pg_trgm`, `pgcrypto`, `postgis`.
- 92 tables, 4 `EXCLUDE USING gist` constraints (booking double-booking,
  master_time_blocks, …), 4 functions + 3 triggers (audit hash-chain),
  all enum-as-TEXT CHECK constraints, FK indexes.
- 56 seed rows: audit-chain anchors (`audit_events`), Moscow `landmarks`,
  `legal_documents`.

Plain `CREATE INDEX` only (no `CONCURRENTLY`), so Flyway runs the whole
baseline in a single transaction — no `.sql.conf` companion needed.

## Schema-review fixes folded in (2026-06-08)

A full DB review ran against the squashed schema; since prod is still fresh,
the actionable, verified findings were folded directly into the baseline
(rather than a V2 forward-fix). Delta vs the raw 82-migration schema is
exactly these 8 changes (apples-to-apples pg_dump diff confirmed, no collateral):

- **+3 native-geography GIST indexes** `idx_{master_profiles,salons,landmarks}_location_geog`
  on `location` (geography). The geo repos use **two** modes — `ST_DWithin(location,
  point::geography, m)` [radius] and `ST_Intersects(location::geometry, envelope)`
  [bbox]. The pre-existing `gist((location::geometry))` indexes serve bbox and are
  **kept**; the new geography indexes back radius search (previously a seq scan).
- **−2 redundant** single-column indexes that were strict prefixes of a composite:
  `idx_master_schedules_master_id`, `idx_analytics_events_event_name`.
- **+1 index + FK** on `notification_email_engagement.user_id` (was NOT NULL with
  neither) → `idx_notification_email_engagement_user_id` + FK to `users(id) ON DELETE CASCADE`.
- **booking_number_seq `CACHE 1`→`50`** (fewer catalog round-trips under load).

### Hardening pass (folded in same dump)

A pg_catalog audit (unindexed FKs, missing PKs, SECURITY DEFINER funcs, function
search_path) drove a hardening pass, also folded into the baseline:

- **+10 indexes covering every previously-unindexed foreign key** (`chat_read_cursors`,
  `client_notes`, `client_tag_assignments`×2, `email_campaign_sends`,
  `recurring_bookings`, `retention_reminders`, `team_chat_reads`, `visit_photos`,
  `waitlist_entries`). Prevents seq scans on cascade-delete + lock contention.
  After this, **every FK has a leading-column index** (re-audit = 0).
- **search_path pinned** (`SET search_path TO 'public', 'pg_temp'`) on all 4 custom
  functions — `audit_events_hash_chain_fn`, `canonical_audit_payload`,
  `update_master_location`, `update_salon_location` — defense-in-depth vs
  search_path hijacking (esp. the security-sensitive audit hash-chain trigger).

A second pg_catalog pass added:

- **+2 CHECK constraints** on the only two enum-as-TEXT columns that lacked one
  (`registration_pending_tokens.provider` → matches the established
  `user_auth_identities.provider` CHECK; `users.deletion_previous_status` →
  UserStatus values, nullable). The other ~29 "enum-suggestive" TEXT columns are
  genuinely free text (external provider IDs, user-entered reasons, client
  device/card type) and correctly carry no CHECK.
- **−20 redundant indexes**, each a strict prefix (space-boundary-verified) of a
  covering composite or unique index that fully serves the same lookups
  including FK cascade (e.g. `idx_bookings_client_id` ⊂ `idx_bookings_client_starts_at`,
  `idx_gift_cards_code` ⊂ the unique on `code`). Zero risk on a fresh DB — we
  simply never create them; add a dedicated index in V2+ only if prod query
  stats later justify one.

Audit confirmed clean: every table has a PK, **no SECURITY DEFINER functions**,
**no redundant indexes**, **every enum-as-TEXT column has a CHECK**, every FK is
indexed, money is BIGINT (no INT overflow), timestamps are TIMESTAMPTZ.

Deliberately NOT changed (by design / deferred): RLS `USING(true)` on payment
tables — meaningful only with the I27 multi-DB-role architecture (deferred per
audit V28); without distinct roles a `USING(...)` policy equals `USING(true)`.
master_profiles wide-table and the audit advisory-lock magic number are
informational only.

Each fold-in was proven by an apples-to-apples pg_dump delta diff (only the
intended objects changed) + the full test suite (5798) green.

## Verification performed

1. **Parity diff** — a DB built from the baseline was `pg_dump`-compared against
   a DB built from the 82 migrations. Identical except (a) pg_dump's random
   `\restrict` session nonce and (b) PostgreSQL's cosmetic re-serialization of
   `= ANY(ARRAY[...])` CHECK constraints on dump→reload (semantically identical).
2. **Full test suite green** — `./gradlew test` (5798 tests) passes; integration
   tests apply the baseline via Flyway against the real `postgis/postgis:18-3.6`
   (Testcontainers) and exercise the schema end-to-end.

## How to regenerate (if ever needed before this lands on a live DB)

```bash
# 1. fresh PostGIS, apply every migration in version order (autocommit — some use
#    CREATE INDEX CONCURRENTLY which can't run in a txn):
docker run -d --name sq -e POSTGRES_DB=qleex -e POSTGRES_USER=qleex \
  -e POSTGRES_PASSWORD=qleex imresamu/postgis:18-3.6      # arm64-native; or postgis/postgis:18-3.6
docker exec sq psql -U qleex -d postgres -c "CREATE DATABASE mig TEMPLATE template1;"
docker cp src/main/resources/db/migration/. sq:/mig/
docker exec sq bash -c 'for f in $(ls /mig/*.sql | sort -V); do psql -q -U qleex -d mig -v ON_ERROR_STOP=1 -f "$f"; done'

# 2. dump schema + seed data (JDBC-safe INSERTs; drop PostGIS ref data):
docker exec sq pg_dump -U qleex -d mig --no-owner --no-privileges --inserts \
  --exclude-table-data=public.spatial_ref_sys > V1__baseline.sql

# 3. strip psql-only lines (\restrict/\unrestrict) and the empty-search_path set_config:
grep -v '^\\' V1__baseline.sql | grep -v "set_config('search_path', '', false)" > cleaned.sql
```

## ⚠️ Constraint when this hasn't shipped yet

This squash assumes the target DB is **fresh** (no `flyway_schema_history`).
The new prod VM has never been bootstrapped, so it applies `V1__baseline`
cleanly. Any dev/CI DB that already ran the old migrations must be **wiped**
(drop + recreate) — `flyway repair` won't reconcile a different V1 checksum.
