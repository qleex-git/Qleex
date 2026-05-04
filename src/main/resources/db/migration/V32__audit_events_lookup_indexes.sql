-- F17 + F23: lookup indexes on `audit_events` for admin / forensic queries.
--
-- F17 — composite (action, created_at DESC):
--   The admin export query is `WHERE action = ? ORDER BY created_at DESC`
--   on a date range (see AuditQueries.findFiltered / findForExport). The
--   single-column `idx_audit_events_action` (V1) satisfies the equality
--   filter, but Postgres still has to sort the matched rows. A composite
--   index in the exact ORDER BY direction skips the sort step and serves
--   the page directly from the index.
--
-- F23 — entity_type, entity_id:
--   Forensic queries like "show all events for entity_type=BOOKING
--   entity_id=X" currently seq-scan the table. Two single-column indexes
--   support both shapes: filter by type alone (admin browse) and the
--   typical per-entity timeline lookup. Composite (entity_type, entity_id)
--   covers both prefixes; bare `entity_id` index is omitted because every
--   live query also constrains entity_type.
--
-- Lock posture: `CREATE INDEX IF NOT EXISTS` (no CONCURRENTLY in a Flyway
-- transactional migration). On `audit_events` (~10s of inserts / sec
-- pre-launch) this is fast and the AccessShareLock duration is bounded.
-- For tables expected to grow past ~5M rows, run `CREATE INDEX
-- CONCURRENTLY` from a separate `--no-transaction` migration as documented
-- in V26 header.

CREATE INDEX IF NOT EXISTS idx_audit_events_action_created_at
    ON audit_events (action ASC, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_audit_events_entity_type_id
    ON audit_events (entity_type, entity_id)
    WHERE entity_type IS NOT NULL;

COMMENT ON INDEX idx_audit_events_action_created_at IS
    'F17 — backs admin date-range export filtered by action; replaces sort step over idx_audit_events_action.';
COMMENT ON INDEX idx_audit_events_entity_type_id IS
    'F23 — backs forensic per-entity timeline queries. Partial index excludes rows without entityType to keep size proportional.';
