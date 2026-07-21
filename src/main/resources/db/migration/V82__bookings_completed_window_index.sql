-- V82 — the completed-bookings counter behind the public landing aggregate
-- (`LandingAggregateRepository.countCompletedBookings`, rendered as the
-- «N записей» chip on the home page and on the SEO landings).
--
-- The counter is a ROLLING 90-DAY WINDOW, not an all-time total, and this index
-- is why that choice is the cheap one as well as the honest one.
--
-- What already existed, and why none of it serves the query:
--   * V11  idx_bookings_completed_revenue (completed_at) WHERE status='COMPLETED'
--          — right predicate, right key column, but carries ONLY completed_at.
--          The landing count joins to master_profiles on master_id (city scope,
--          visibility predicate), so every row in the window would need a heap
--          fetch just to read master_id.
--   * V61  idx_bookings_master_completed_starts (master_id, starts_at)
--          WHERE status='COMPLETED' — keyed on starts_at, not completed_at, and
--          leading on master_id: usable for "one master's bookings", useless as
--          the driving side of a platform-wide time window.
--   * V1   idx_bookings_rebook_keyset (client_id, master_id, starts_at DESC)
--          WHERE status='COMPLETED' — leads on client_id; same objection.
--   * V1   idx_bookings_status (status) — a single-value probe on the largest
--          status bucket; the planner will prefer a seq scan over it.
--
-- So: (completed_at, master_id) partial on status='COMPLETED'.
--   * The 90-day predicate becomes a bounded range scan on the leading column
--     rather than a full traversal of every COMPLETED booking ever recorded —
--     the cost of the counter stays flat as history accumulates, which an
--     all-time COUNT(*) explicitly does not.
--   * master_id rides along, so the window scan is INDEX-ONLY and feeds the
--     hash join against the (small) master_profiles build side without touching
--     the bookings heap at all. That is the whole reason master_id is in the key
--     rather than the index being left as V11 wrote it.
--   * Partial on status='COMPLETED' — CANCELLED / NO_SHOW / PENDING /
--     CONFIRMED / CLIENT_ARRIVED rows are not merely filtered out at query time,
--     they are not in the index. A public trust counter cannot be inflated by a
--     status the index does not contain.
--
-- Category scoping resolves through bookings.service_id → master_services.id
-- (FK, PK lookup) — a nested loop over the already-bounded window, no extra
-- index needed; idx_bookings_service_id stays for the FK's own sake.
CREATE INDEX idx_bookings_completed_window
    ON bookings (completed_at, master_id)
    WHERE status = 'COMPLETED';

-- idx_bookings_completed_revenue is now a STRICT PREFIX of the above: same
-- partial predicate, key (completed_at) vs (completed_at, master_id). Per the
-- repo's own DB-hardening rule ("−20 избыточных индексов — каждый строгий
-- префикс покрывающего", docs/runbooks/migration-squash.md, and the identical
-- move in V80 for idx_master_services_category_active) the prefix is dropped:
-- keeping both pays double write amplification on every booking completion for
-- zero read benefit. The V11 revenue SUM reads
-- service_price_snapshot_kopecks, which lives in neither index, so it heap-
-- fetches either way — it loses nothing here and gains the same range scan.
DROP INDEX IF EXISTS idx_bookings_completed_revenue;

-- Non-concurrent CREATE/DROP INDEX: the prod DB is not yet bootstrapped (no data
-- to lock) — consistent with the V1 baseline's index policy, with V11/V61/V80,
-- and with Flyway running each migration in a single transaction.
