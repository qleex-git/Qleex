-- Fast "all audit events referencing this id" lookups.
--
-- The admin audit UI resolves the UUIDs inside audit_events.metadata (clientId,
-- serviceId, masterId, bookingId, user ids, …) to names and lets an operator pivot
-- from any resolved reference to every event whose metadata contains that id. That
-- pivot runs `metadata @> jsonb_build_object(:key, :id)` (AuditQueries.findByMetadataRef).
--
-- jsonb_path_ops indexes exactly the @> containment operator that query uses and is
-- more compact than the default jsonb_ops (it doesn't index keys for existence `?`,
-- which the audit path never needs). Non-CONCURRENT is fine: the prod DB is not yet
-- bootstrapped, so this runs inside the Flyway transaction on a fresh table.
CREATE INDEX IF NOT EXISTS idx_audit_events_metadata_gin
    ON audit_events USING gin (metadata jsonb_path_ops);
